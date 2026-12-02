package com.military.intelligence.config;

import com.military.intelligence.service.RlsService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.env.MockEnvironment;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

class RlsEnforcingDataSourceTest {

    private static Connection mockPostgresConnection(Statement st) throws SQLException {
        Connection raw = Mockito.mock(Connection.class);
        DatabaseMetaData meta = Mockito.mock(DatabaseMetaData.class);
        Mockito.when(raw.getMetaData()).thenReturn(meta);
        Mockito.when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        Mockito.when(raw.createStatement()).thenReturn(st);
        Mockito.when(raw.getAutoCommit()).thenReturn(true);
        Mockito.when(raw.isClosed()).thenReturn(false);
        return raw;
    }

    @Test
    void getConnectionSetsActiveRoleAndCloseResetsRole() throws Exception {
        DataSource target = Mockito.mock(DataSource.class);
        Statement st = Mockito.mock(Statement.class);
        Connection raw = mockPostgresConnection(st);
        Mockito.when(target.getConnection()).thenReturn(raw);

        RlsEnforcingDataSource ds = new RlsEnforcingDataSource(target, true);
        RlsService rls = new RlsService();

        try (Connection c1 = ds.getConnection()) {
            assertNotNull(c1);
        }
        rls.runAsTraining(() -> {
            try (Connection c2 = ds.getConnection()) {
                assertNotNull(c2);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });

        var inOrder = Mockito.inOrder(st, raw);
        inOrder.verify(st).execute("SET ROLE app_real");
        inOrder.verify(st).execute("RESET ROLE");
        inOrder.verify(raw).close();
        inOrder.verify(st).execute("SET ROLE app_training");
        inOrder.verify(st).execute("RESET ROLE");
        inOrder.verify(raw).close();
    }

    @Test
    void setRoleFailureFailsClosedByClosingRawConnectionAndRethrowing() throws Exception {
        DataSource target = Mockito.mock(DataSource.class);
        Statement st = Mockito.mock(Statement.class);
        Connection raw = mockPostgresConnection(st);
        Mockito.when(target.getConnection()).thenReturn(raw);
        Mockito.when(st.execute("SET ROLE app_real")).thenThrow(new SQLException("role missing"));

        RlsEnforcingDataSource ds = new RlsEnforcingDataSource(target, true);
        assertThrows(SQLException.class, ds::getConnection);
        Mockito.verify(raw).close();
    }

    @Test
    void abortedTransactionRollsBackBeforeResettingRoleOnClose() throws Exception {
        DataSource target = Mockito.mock(DataSource.class);
        Statement st = Mockito.mock(Statement.class);
        Connection raw = mockPostgresConnection(st);
        Mockito.when(raw.getAutoCommit()).thenReturn(false);
        Mockito.when(target.getConnection()).thenReturn(raw);
        Mockito.when(st.execute("RESET ROLE"))
                .thenThrow(new SQLException("current transaction is aborted", "25P02"))
                .thenReturn(true);

        RlsEnforcingDataSource ds = new RlsEnforcingDataSource(target, true);
        Connection proxy = ds.getConnection();
        proxy.close();

        var inOrder = Mockito.inOrder(st, raw);
        inOrder.verify(st).execute("SET ROLE app_real");
        inOrder.verify(st).execute("RESET ROLE");
        inOrder.verify(raw).rollback();
        inOrder.verify(st).execute("RESET ROLE");
        inOrder.verify(raw).close();
    }

    @Test
    void nonPostgresDataSourcePassesThroughWithoutSetRole() throws Exception {
        DataSource target = Mockito.mock(DataSource.class);
        Connection raw = Mockito.mock(Connection.class);
        DatabaseMetaData meta = Mockito.mock(DatabaseMetaData.class);
        Mockito.when(raw.getMetaData()).thenReturn(meta);
        Mockito.when(meta.getDatabaseProductName()).thenReturn("H2");
        Mockito.when(target.getConnection()).thenReturn(raw);

        RlsEnforcingDataSource ds = new RlsEnforcingDataSource(target, true);
        Connection conn = ds.getConnection();
        assertSame(raw, conn);
        Mockito.verify(raw, Mockito.never()).createStatement();
    }

    @Test
    void rlsConfigPostProcessorWrapsOnceWhenEnabled() {
        DataSource target = Mockito.mock(DataSource.class);
        var bpp = RlsConfig.rlsDataSourcePostProcessor(new MockEnvironment().withProperty("app.rls.enabled", "true"));
        Object wrapped = bpp.postProcessAfterInitialization(target, "dataSource");
        assertInstanceOf(RlsEnforcingDataSource.class, wrapped);
        Object same = bpp.postProcessAfterInitialization(wrapped, "dataSource");
        assertSame(wrapped, same);

        var disabledBpp = RlsConfig.rlsDataSourcePostProcessor(new MockEnvironment().withProperty("app.rls.enabled", "false"));
        assertSame(target, disabledBpp.postProcessAfterInitialization(target, "dataSource"));
    }
}
