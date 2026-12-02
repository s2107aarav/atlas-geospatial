package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Active PostgreSQL Row-Level Security (RLS) session/transaction role manager
 * and live introspection service.
 *
 * <p>Connections borrowed through {@code RlsEnforcingDataSource} execute
 * {@code SET ROLE <activeRole>} (defaulting to {@value #ROLE_REAL}) and
 * {@code RESET ROLE} before returning to the pool. When running inside an
 * active Spring transaction, {@link #asTraining(Supplier)} / {@link #asReal(Supplier)}
 * also issue {@code SET LOCAL ROLE} on the transactional connection and restore
 * the prior role in {@code finally}.
 */
@Service
public class RlsService {

    private static final Logger log = LoggerFactory.getLogger(RlsService.class);

    public static final String ROLE_REAL = "app_real";
    public static final String ROLE_TRAINING = "app_training";
    private static final Set<String> ALLOWED_ROLES = Set.of(ROLE_REAL, ROLE_TRAINING);

    private static final ThreadLocal<String> ROLE_CTX = new ThreadLocal<>();

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired(required = false)
    private DataSource dataSource;

    @Value("${app.rls.enabled:true}")
    private boolean rlsEnabled = true;

    public RlsService() {
    }

    public RlsService(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public static String activeRole() {
        String role = ROLE_CTX.get();
        return role == null ? ROLE_REAL : validateRole(role);
    }

    public static String validateRole(String role) {
        if (role == null || !ALLOWED_ROLES.contains(role)) {
            throw new IllegalArgumentException("Unsupported RLS role: " + role);
        }
        return role;
    }

    public <T> T asReal(Supplier<T> fn) {
        return withRole(ROLE_REAL, fn);
    }

    public <T> T asTraining(Supplier<T> fn) {
        return withRole(ROLE_TRAINING, fn);
    }

    public void runAsReal(Runnable fn) {
        withRole(ROLE_REAL, () -> {
            fn.run();
            return null;
        });
    }

    public void runAsTraining(Runnable fn) {
        withRole(ROLE_TRAINING, () -> {
            fn.run();
            return null;
        });
    }

    public <T> T withRole(String role, Supplier<T> fn) {
        String target = validateRole(role);
        String previous = ROLE_CTX.get();
        String priorEffective = previous != null ? previous : ROLE_REAL;
        ROLE_CTX.set(target);
        boolean switchedInTx = false;
        try {
            switchedInTx = applyRoleIfActiveTransaction(target);
            return fn.get();
        } finally {
            if (previous == null) {
                ROLE_CTX.remove();
            } else {
                ROLE_CTX.set(previous);
            }
            if (switchedInTx) {
                restoreRoleInActiveTransaction(priorEffective);
            }
        }
    }

    private boolean applyRoleIfActiveTransaction(String role) {
        if (!rlsEnabled || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return false;
        }
        if (dataSource != null && TransactionSynchronizationManager.hasResource(dataSource)) {
            Connection con = DataSourceUtils.getConnection(dataSource);
            try {
                if (!isPostgres(con)) {
                    return false;
                }
                try (Statement st = con.createStatement()) {
                    st.execute("SET LOCAL ROLE " + role);
                }
                return true;
            } catch (SQLException ex) {
                throw new IllegalStateException("Failed to enforce transactional RLS role " + role, ex);
            } finally {
                DataSourceUtils.releaseConnection(con, dataSource);
            }
        }
        if (entityManager != null) {
            entityManager.createNativeQuery("SET LOCAL ROLE " + role).executeUpdate();
            return true;
        }
        return false;
    }

    private void restoreRoleInActiveTransaction(String priorRole) {
        if (!rlsEnabled || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return;
        }
        String validated = validateRole(priorRole);
        try {
            if (dataSource != null && TransactionSynchronizationManager.hasResource(dataSource)) {
                Connection con = DataSourceUtils.getConnection(dataSource);
                try {
                    if (isPostgres(con)) {
                        try (Statement st = con.createStatement()) {
                            st.execute("SET LOCAL ROLE " + validated);
                        }
                    }
                } finally {
                    DataSourceUtils.releaseConnection(con, dataSource);
                }
            } else if (entityManager != null) {
                entityManager.createNativeQuery("SET LOCAL ROLE " + validated).executeUpdate();
            }
        } catch (Exception ex) {
            log.debug("Could not restore transactional RLS role to {} (transaction may be rolled back): {}",
                    validated, ex.getMessage());
        }
    }

    private static boolean isPostgres(Connection con) throws SQLException {
        DatabaseMetaData meta = con.getMetaData();
        String product = meta != null ? meta.getDatabaseProductName() : null;
        return product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            List<Object> rolesRaw = entityManager.createNativeQuery(
                    "SELECT rolname FROM pg_roles WHERE rolname IN ('app_real','app_training') ORDER BY rolname")
                    .getResultList();
            List<String> roles = new ArrayList<>();
            for (Object r : rolesRaw) {
                roles.add(String.valueOf(r));
            }
            out.put("rolesPresent", roles);

            List<Object[]> policiesRaw = entityManager.createNativeQuery(
                    "SELECT tablename, policyname FROM pg_policies "
                    + "WHERE tablename IN ('evidence','hypothesis_evidence') ORDER BY tablename, policyname")
                    .getResultList();
            List<String> names = new ArrayList<>();
            for (Object[] r : policiesRaw) {
                names.add(r[0] + "." + r[1]);
            }
            out.put("policies", names);

            List<Object> forceRaw = entityManager.createNativeQuery(
                    "SELECT c.relname FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE n.nspname = 'public' "
                    + "AND c.relname IN ('evidence','hypothesis_evidence') "
                    + "AND c.relrowsecurity AND c.relforcerowsecurity "
                    + "ORDER BY c.relname")
                    .getResultList();
            List<String> forceTables = new ArrayList<>();
            for (Object f : forceRaw) {
                forceTables.add(String.valueOf(f));
            }
            out.put("forceRlsTables", forceTables);

            String sessionRole = currentRole();
            String sessionUser = currentSessionUser();
            out.put("sessionRole", sessionRole);
            out.put("sessionUser", sessionUser);

            boolean hasBothRoles = roles.contains(ROLE_REAL) && roles.contains(ROLE_TRAINING);
            boolean hasForceOnBoth = forceTables.contains("evidence") && forceTables.contains("hypothesis_evidence");
            boolean hasEvidencePolicies = names.stream().anyMatch(p -> p.startsWith("evidence."));
            boolean hasHypothesisPolicies = names.stream().anyMatch(p -> p.startsWith("hypothesis_evidence."));
            boolean scopedRoleActive = ROLE_REAL.equals(sessionRole) || ROLE_TRAINING.equals(sessionRole);
            boolean active = rlsEnabled && hasBothRoles && hasForceOnBoth && hasEvidencePolicies
                    && hasHypothesisPolicies && scopedRoleActive;

            out.put("active", active);
            out.put("enforcing", active
                    ? "active (session role=" + sessionRole + ", FORCE RLS + triggers + service-422)"
                    : "inactive (session role=" + sessionRole + ", missing roles/policies/force-rls or role switching disabled)");
        } catch (Exception e) {
            out.put("active", false);
            out.put("enforcing", "inactive (RLS introspection unavailable)");
            out.put("error", "RLS introspection unavailable: " + e.getMessage());
        }
        return out;
    }

    private String currentRole() {
        try {
            Object v = entityManager.createNativeQuery("SELECT current_user").getSingleResult();
            return String.valueOf(v);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String currentSessionUser() {
        try {
            Object v = entityManager.createNativeQuery("SELECT session_user").getSingleResult();
            return String.valueOf(v);
        } catch (Exception e) {
            return "unknown";
        }
    }
}
