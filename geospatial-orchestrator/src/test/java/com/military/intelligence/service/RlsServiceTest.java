package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RlsServiceTest {

    @AfterEach
    void cleanupTxSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void statusReportsActiveWhenRolesPoliciesForceAndSessionRolePresent() {
        EntityManager em = Mockito.mock(EntityManager.class);
        Query qRoles = Mockito.mock(Query.class);
        Query qPolicies = Mockito.mock(Query.class);
        Query qForce = Mockito.mock(Query.class);
        Query qCurrentUser = Mockito.mock(Query.class);
        Query qSessionUser = Mockito.mock(Query.class);

        Mockito.when(em.createNativeQuery(Mockito.contains("FROM pg_roles"))).thenReturn(qRoles);
        Mockito.when(em.createNativeQuery(Mockito.contains("FROM pg_policies"))).thenReturn(qPolicies);
        Mockito.when(em.createNativeQuery(Mockito.contains("FROM pg_class"))).thenReturn(qForce);
        Mockito.when(em.createNativeQuery("SELECT current_user")).thenReturn(qCurrentUser);
        Mockito.when(em.createNativeQuery("SELECT session_user")).thenReturn(qSessionUser);

        Mockito.when(qRoles.getResultList()).thenReturn(List.of("app_real", "app_training"));
        Mockito.when(qPolicies.getResultList()).thenReturn(List.of(
                new Object[] { "evidence", "evidence_real_only" },
                new Object[] { "hypothesis_evidence", "hypothesis_evidence_select_real" }
        ));
        Mockito.when(qForce.getResultList()).thenReturn(List.of("evidence", "hypothesis_evidence"));
        Mockito.when(qCurrentUser.getSingleResult()).thenReturn("app_real");
        Mockito.when(qSessionUser.getSingleResult()).thenReturn("postgres");

        RlsService svc = new RlsService(em);
        Map<String, Object> status = svc.status();

        assertEquals(Boolean.TRUE, status.get("active"));
        assertEquals("app_real", status.get("sessionRole"));
        assertEquals("postgres", status.get("sessionUser"));
        assertTrue(String.valueOf(status.get("enforcing")).startsWith("active"));
    }

    @Test
    void statusReportsInactiveWhenSessionRoleIsPostgresOrPoliciesMissing() {
        EntityManager em = Mockito.mock(EntityManager.class);
        Query qRoles = Mockito.mock(Query.class);
        Query qPolicies = Mockito.mock(Query.class);
        Query qForce = Mockito.mock(Query.class);
        Query qCurrentUser = Mockito.mock(Query.class);
        Query qSessionUser = Mockito.mock(Query.class);

        Mockito.when(em.createNativeQuery(Mockito.contains("FROM pg_roles"))).thenReturn(qRoles);
        Mockito.when(em.createNativeQuery(Mockito.contains("FROM pg_policies"))).thenReturn(qPolicies);
        Mockito.when(em.createNativeQuery(Mockito.contains("FROM pg_class"))).thenReturn(qForce);
        Mockito.when(em.createNativeQuery("SELECT current_user")).thenReturn(qCurrentUser);
        Mockito.when(em.createNativeQuery("SELECT session_user")).thenReturn(qSessionUser);

        Mockito.when(qRoles.getResultList()).thenReturn(List.of("app_real", "app_training"));
        Mockito.when(qPolicies.getResultList()).thenReturn(List.<Object[]>of(
                new Object[] { "evidence", "evidence_real_only" }
        ));
        Mockito.when(qForce.getResultList()).thenReturn(List.of("evidence", "hypothesis_evidence"));
        Mockito.when(qCurrentUser.getSingleResult()).thenReturn("postgres");
        Mockito.when(qSessionUser.getSingleResult()).thenReturn("postgres");

        RlsService svc = new RlsService(em);
        Map<String, Object> status = svc.status();

        assertEquals(Boolean.FALSE, status.get("active"));
        assertEquals("postgres", status.get("sessionRole"));
        assertTrue(String.valueOf(status.get("enforcing")).startsWith("inactive"));
    }

    @Test
    void asTrainingScopesAndRestoresRoleEvenOnException() {
        RlsService svc = new RlsService();
        assertEquals(RlsService.ROLE_REAL, RlsService.activeRole());

        String inside = svc.asTraining(() -> {
            assertEquals(RlsService.ROLE_TRAINING, RlsService.activeRole());
            return "ok";
        });
        assertEquals("ok", inside);
        assertEquals(RlsService.ROLE_REAL, RlsService.activeRole());

        assertThrows(IllegalStateException.class, () -> svc.runAsTraining(() -> {
            assertEquals(RlsService.ROLE_TRAINING, RlsService.activeRole());
            throw new IllegalStateException("boom");
        }));
        assertEquals(RlsService.ROLE_REAL, RlsService.activeRole());
    }

    @Test
    void unsupportedRoleRejectedWithoutModifyingThreadLocal() {
        RlsService svc = new RlsService();
        assertThrows(IllegalArgumentException.class, () -> RlsService.validateRole("postgres"));
        assertThrows(IllegalArgumentException.class, () -> svc.withRole("app_real; DROP TABLE evidence", () -> "x"));
        assertEquals(RlsService.ROLE_REAL, RlsService.activeRole());
    }

    @Test
    void asTrainingAppliesAndRestoresSetLocalRoleInsideActiveTransaction() throws Exception {
        DataSource ds = Mockito.mock(DataSource.class);
        Connection con = Mockito.mock(Connection.class);
        DatabaseMetaData meta = Mockito.mock(DatabaseMetaData.class);
        Statement st = Mockito.mock(Statement.class);
        Mockito.when(con.getMetaData()).thenReturn(meta);
        Mockito.when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        Mockito.when(con.createStatement()).thenReturn(st);

        RlsService svc = new RlsService();
        ReflectionTestUtils.setField(svc, "dataSource", ds);

        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.bindResource(ds, new ConnectionHolder(con));
        try {
            String result = svc.asTraining(() -> {
                assertEquals(RlsService.ROLE_TRAINING, RlsService.activeRole());
                return "done";
            });
            assertEquals("done", result);
            assertEquals(RlsService.ROLE_REAL, RlsService.activeRole());
        } finally {
            TransactionSynchronizationManager.unbindResource(ds);
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }

        var inOrder = Mockito.inOrder(st);
        inOrder.verify(st).execute("SET LOCAL ROLE app_training");
        inOrder.verify(st).execute("SET LOCAL ROLE app_real");
    }
}
