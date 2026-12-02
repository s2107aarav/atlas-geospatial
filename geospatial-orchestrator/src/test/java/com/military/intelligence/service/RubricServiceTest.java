package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;

class RubricServiceTest {

    private RubricService service(long modalities, long origins, long contradictions,
                                  long gaps, long taint) {
        EntityManager em = Mockito.mock(EntityManager.class);
        Mockito.when(em.createNativeQuery(anyString())).thenAnswer(i -> {
            String sql = i.getArgument(0);
            Query q = Mockito.mock(Query.class);
            Mockito.when(q.setParameter(eq("iid"), any())).thenReturn(q);
            long v;
            if (sql.contains("DISTINCT source_type")) v = modalities;
            else if (sql.contains("DISTINCT publisher")) v = origins;
            else if (sql.contains("v_hypothesis_conflicts")) v = contradictions;
            else if (sql.contains("collection_gap")) v = gaps;
            else v = taint;
            Mockito.when(q.getSingleResult()).thenReturn(v);
            return q;
        });
        var s = new RubricService();
        ReflectionTestUtils.setField(s, "entityManager", em);
        ReflectionTestUtils.setField(s, "rls", new RlsService());
        return s;
    }

    @Test
    void highRequiresAllFive() {
        var out = service(2, 2, 0, 0, 0).evaluate(UUID.randomUUID());
        assertEquals("HIGH", out.get("maxAllowed"));
    }

    @Test
    void contradictionCapsBelowHigh() {
        var out = service(3, 3, 1, 0, 0).evaluate(UUID.randomUUID());
        assertNotEquals("HIGH", out.get("maxAllowed"));
    }

    @Test
    void thinEvidenceIsLow() {
        var out = service(1, 0, 0, 2, 0).evaluate(UUID.randomUUID());
        assertEquals("LOW", out.get("maxAllowed"));
    }
}
