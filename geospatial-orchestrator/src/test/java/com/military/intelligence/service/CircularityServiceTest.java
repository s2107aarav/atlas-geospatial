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

class CircularityServiceTest {

    @Test
    void cosineAndParse() {
        float[] a = {1, 0, 0};
        assertEquals(1.0, CircularityService.cosine(a, a.clone()), 1e-9);
        assertEquals(0.0, CircularityService.cosine(a, new float[]{0, 1, 0}), 1e-9);
        assertEquals(0.0, CircularityService.cosine(a, new float[3]), 1e-9);
        float[] p = CircularityService.parseVectorLiteral("[0.5, -1.25, 3]");
        assertArrayEquals(new float[]{0.5f, -1.25f, 3f}, p, 1e-6f);
    }

    @Test
    void componentsCollapseDuplicates() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        List<UUID> ids = List.of(a, b, c);
        List<Map<String, Object>> pairs = List.of(Map.of("a", a, "b", b, "cosine", 0.97));
        assertEquals(2, CircularityService.components(ids, pairs));
        assertEquals(3, CircularityService.components(ids, List.of()));
    }

    private CircularityService serviceWithRows(List<Object[]> vecRows, List<UUID> linked) {
        EntityManager em = Mockito.mock(EntityManager.class);
        Mockito.when(em.createNativeQuery(anyString())).thenAnswer(i -> {
            String sql = i.getArgument(0);
            Query q = Mockito.mock(Query.class);
            Mockito.when(q.setParameter(eq("iid"), any())).thenReturn(q);
            Mockito.when(q.setParameter(eq("hid"), any())).thenReturn(q);
            Mockito.when(q.setParameter(eq("hid"), any())).thenReturn(q);
            if (sql.contains("FROM text_embedding")) {
                Mockito.when(q.getResultList()).thenReturn(vecRows);
            } else {
                Mockito.when(q.getResultList()).thenReturn(linked);
            }
            return q;
        });
        var s = new CircularityService();
        ReflectionTestUtils.setField(s, "entityManager", em);
        return s;
    }

    private static String lit(float... xs) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < xs.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(xs[i]);
        }
        return sb.append("]").toString();
    }

    @Test
    void nearDuplicatePairFlagged() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        var rows = List.<Object[]>of(
                new Object[]{a, "DOCUMENT", "alpha", lit(1, 0, 0)},
                new Object[]{b, "DOCUMENT", "alpha copy", lit(0.99f, 0.01f, 0)},
                new Object[]{c, "DOCUMENT", "unrelated", lit(0, 0, 1)});
        var s = serviceWithRows(rows, List.of());
        var pairs = s.derivativePairs(UUID.randomUUID());
        assertEquals(1, pairs.size());
        assertEquals("DERIVATIVE_CANDIDATE", pairs.get(0).get("verdict"));
        assertTrue((Double) pairs.get(0).get("cosine") > 0.94);
    }

    @Test
    void originsCountComponentsNotDocuments() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        var rows = List.<Object[]>of(
                new Object[]{a, "DOCUMENT", "alpha", lit(1, 0, 0)},
                new Object[]{b, "DOCUMENT", "alpha copy", lit(0.99f, 0.01f, 0)},
                new Object[]{c, "DOCUMENT", "other", lit(0, 0, 1)});
        var emService = serviceWithRows(rows, List.of(a, b, c));
        // originsForHypothesis re-queries linked ids; stub both shapes.
        var out = emService.originsForHypothesis(UUID.randomUUID(), UUID.randomUUID());
        assertEquals(3, out.get("supportingCount"));
        assertEquals(2, out.get("independentOrigins"));
    }

    @Test
    void mismatchedVectorChunkSkippedFromAverageDivisor() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        // Doc 'a' has one 3D chunk [1,0,0] and one corrupted 2D chunk [9,9] which must be skipped
        // cleanly without inflating the divisor from 1 to 2.
        var rows = List.<Object[]>of(
                new Object[]{a, "DOCUMENT", "alpha", lit(1, 0, 0)},
                new Object[]{a, "DOCUMENT", "alpha", lit(9, 9)},
                new Object[]{b, "DOCUMENT", "copy", lit(1, 0, 0)});
        var s = serviceWithRows(rows, List.of());
        var vecs = s.docVectors(UUID.randomUUID());
        var docA = vecs.stream().filter(d -> d.evidenceId().equals(a)).findFirst().orElseThrow();
        assertArrayEquals(new float[]{1f, 0f, 0f}, docA.vec(), 1e-6f);
    }
}
