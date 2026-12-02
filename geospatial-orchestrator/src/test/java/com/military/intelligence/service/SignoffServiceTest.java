package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;

class SignoffServiceTest {

    private SignoffService service(long hyps, long untested, long unadjudicated,
                                   long openReqs, long openGaps, long taint) {
        EntityManager em = Mockito.mock(EntityManager.class);
        Mockito.when(em.createNativeQuery(anyString())).thenAnswer(i -> {
            String sql = i.getArgument(0);
            Query q = Mockito.mock(Query.class);
            Mockito.when(q.setParameter(eq("iid"), any())).thenReturn(q);
            long v;
            if (sql.contains("hypothesis_evidence he JOIN")) v = taint;
            else if (sql.contains("FROM hypothesis WHERE")) v = hyps;
            else if (sql.contains("he.stance IN")) v = untested;
            else if (sql.contains("h.status = 'OPEN'")) v = unadjudicated;
            else if (sql.contains("FROM requirement")) v = openReqs;
            else if (sql.contains("FROM collection_gap")) v = openGaps;
            else v = taint;
            Mockito.when(q.getSingleResult()).thenReturn(v);
            return q;
        });
        var s = new SignoffService();
        ReflectionTestUtils.setField(s, "entityManager", em);
        ReflectionTestUtils.setField(s, "rls", new RlsService());
        return s;
    }

    @Test
    void cleanInvestigationPasses() {
        var out = service(2, 0, 0, 0, 0, 0).checklist(UUID.randomUUID());
        assertEquals(true, out.get("pass"));
    }

    @Test
    void singleHypothesisFails() {
        var out = service(1, 0, 0, 0, 0, 0).checklist(UUID.randomUUID());
        assertEquals(false, out.get("pass"));
    }

    @Test
    void taintFails() {
        var out = service(2, 0, 0, 0, 0, 1).checklist(UUID.randomUUID());
        assertEquals(false, out.get("pass"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) out.get("checks");
        assertTrue(checks.stream().anyMatch(c -> c.get("id").equals("synthetic-taint-disclosed")
                && Boolean.FALSE.equals(c.get("pass"))));
    }
}
