package com.military.intelligence.config;

import com.military.intelligence.service.RlsService;
import org.springframework.jdbc.datasource.ConnectionProxy;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

/**
 * Wraps the primary {@link DataSource} to enforce PostgreSQL Row-Level Security
 * roles on every borrowed JDBC connection.
 *
 * <p>On {@link #getConnection()}, executes {@code SET ROLE <activeRole>} and
 * fails closed (closing the underlying connection and rethrowing) if setting the
 * role fails. On proxy {@link Connection#close()}, executes {@code RESET ROLE}
 * (rolling back first if the connection is in an aborted transaction state) so
 * pooled connections never leak roles across borrows.
 */
public class RlsEnforcingDataSource extends DelegatingDataSource {

    private final boolean enabled;
    private volatile Boolean postgres;

    public RlsEnforcingDataSource(DataSource targetDataSource) {
        this(targetDataSource, true);
    }

    public RlsEnforcingDataSource(DataSource targetDataSource, boolean enabled) {
        super(targetDataSource);
        this.enabled = enabled;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return enforceRole(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return enforceRole(super.getConnection(username, password));
    }

    private Connection enforceRole(Connection raw) throws SQLException {
        if (raw == null || !enabled) {
            return raw;
        }
        try {
            if (!isPostgresConnection(raw)) {
                return raw;
            }
            String role = RlsService.activeRole();
            try (Statement st = raw.createStatement()) {
                st.execute("SET ROLE " + role);
            }
        } catch (SQLException | RuntimeException ex) {
            try {
                raw.close();
            } catch (SQLException closeEx) {
                ex.addSuppressed(closeEx);
            }
            if (ex instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            throw new SQLException("Failed to enforce PostgreSQL RLS role", ex);
        }
        return (Connection) Proxy.newProxyInstance(
                ConnectionProxy.class.getClassLoader(),
                new Class<?>[] { ConnectionProxy.class },
                new RoleResettingInvocationHandler(raw)
        );
    }

    private boolean isPostgresConnection(Connection raw) throws SQLException {
        Boolean cached = this.postgres;
        if (cached != null) {
            return cached;
        }
        DatabaseMetaData meta = raw.getMetaData();
        String product = meta != null ? meta.getDatabaseProductName() : null;
        boolean isPg = product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
        this.postgres = isPg;
        return isPg;
    }

    private static final class RoleResettingInvocationHandler implements InvocationHandler {
        private final Connection raw;

        private RoleResettingInvocationHandler(Connection raw) {
            this.raw = raw;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            int paramCount = method.getParameterCount();

            if ("getTargetConnection".equals(name) && paramCount == 0) {
                return raw;
            }
            if ("equals".equals(name) && paramCount == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && paramCount == 0) {
                return System.identityHashCode(proxy);
            }
            if ("unwrap".equals(name) && paramCount == 1) {
                Class<?> iface = (Class<?>) args[0];
                if (iface.isInstance(proxy)) {
                    return proxy;
                }
            }
            if ("isWrapperFor".equals(name) && paramCount == 1) {
                Class<?> iface = (Class<?>) args[0];
                if (iface.isInstance(proxy)) {
                    return true;
                }
            }
            if ("close".equals(name) && paramCount == 0) {
                closeAndReset();
                return null;
            }

            try {
                return method.invoke(raw, args);
            } catch (InvocationTargetException ex) {
                throw ex.getTargetException();
            }
        }

        private void closeAndReset() throws SQLException {
            SQLException resetFailure = null;
            try {
                if (!raw.isClosed()) {
                    try {
                        if (!raw.getAutoCommit()) {
                            try (Statement st = raw.createStatement()) {
                                st.execute("RESET ROLE");
                            } catch (SQLException abortedTx) {
                                raw.rollback();
                                try (Statement st = raw.createStatement()) {
                                    st.execute("RESET ROLE");
                                }
                            }
                        } else {
                            try (Statement st = raw.createStatement()) {
                                st.execute("RESET ROLE");
                            }
                        }
                    } catch (SQLException ex) {
                        resetFailure = ex;
                    }
                }
            } finally {
                try {
                    raw.close();
                } catch (SQLException closeEx) {
                    if (resetFailure != null) {
                        closeEx.addSuppressed(resetFailure);
                    }
                    throw closeEx;
                }
            }
            if (resetFailure != null) {
                throw resetFailure;
            }
        }
    }
}
