package com.military.intelligence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 15: entity-resolution accuracy on curated fixture v1 (30 pairs).
 * The fixture IS the spec: accuracy bar 0.85. Failures mean the scorer or
 * the fixture changed — update the fixture deliberately, never silently.
 */
class EntityBenchmarkTest {

    @SuppressWarnings("unchecked")
    @Test
    void accuracyOnFixtureV1() throws Exception {
        Map<String, Object> root;
        try (InputStream in = getClass().getResourceAsStream("/benchmarks/entity_bench_v1.json")) {
            assertNotNull(in, "fixture missing from test resources");
            root = new ObjectMapper().readValue(in, new TypeReference<Map<String, Object>>() {});
        }
        List<Map<String, Object>> pairs = (List<Map<String, Object>>) root.get("pairs");
        assertEquals(30, pairs.size());
        EntityMatchService svc = new EntityMatchService(
                Mockito.mock(com.military.intelligence.repository.ResolvedEntityRepository.class));
        int correct = 0;
        List<String> misses = new ArrayList<>();
        for (Map<String, Object> p : pairs) {
            var a = ctx((Map<String, Object>) p.get("a"));
            var b = ctx((Map<String, Object>) p.get("b"));
            // shared-evidence flag forces one common evidence id
            if (Boolean.TRUE.equals(((Map<String, Object>) p.get("b")).get("sharedEvidence"))) {
                UUID shared = UUID.randomUUID();
                a = withEvidence(a, shared);
                b = withEvidence(b, shared);
            }
            String got = svc.score(a, b).resolution();
            boolean ok = p.containsKey("expected")
                    ? got.equals(p.get("expected"))
                    : ((List<String>) p.get("expected_any")).contains(got);
            if (ok) correct++;
            else misses.add(a.names() + " vs " + b.names() + " -> " + got + " (want "
                    + p.getOrDefault("expected", p.get("expected_any")) + ")");
        }
        double acc = (double) correct / pairs.size();
        System.out.println("ENTITY_BENCH_V1 accuracy=" + acc + " (" + correct + "/" + pairs.size() + ")");
        for (String m : misses) System.out.println("  MISS " + m);
        assertTrue(acc >= 0.85, "accuracy " + acc + " below bar; misses: " + misses);
    }

    private static EntityMatchService.EntityContext withEvidence(
            EntityMatchService.EntityContext c, UUID shared) {
        Set<UUID> ev = new HashSet<>(c.evidenceIds());
        ev.add(shared);
        return new EntityMatchService.EntityContext(UUID.randomUUID(), "FACILITY",
                c.names(), ev, c.publishers(), c.sourceUris(), c.coords(), c.instants());
    }

    @SuppressWarnings("unchecked")
    private static EntityMatchService.EntityContext ctx(Map<String, Object> m) {
        Set<String> names = new HashSet<>((List<String>) m.get("names"));
        List<double[]> coords = new ArrayList<>();
        for (List<Number> p : (List<List<Number>>) m.getOrDefault("coords", List.of())) {
            coords.add(new double[]{p.get(0).doubleValue(), p.get(1).doubleValue()});
        }
        List<Long> times = new ArrayList<>();
        for (Number t : (List<Number>) m.getOrDefault("times", List.of())) times.add(t.longValue());
        Set<String> pubs = new HashSet<>((List<String>) m.getOrDefault("pubs", List.of()));
        Set<UUID> ev = new HashSet<>();
        for (int i = 0; i < Math.max(1, names.size()); i++) ev.add(UUID.randomUUID());
        return new EntityMatchService.EntityContext(UUID.randomUUID(), "FACILITY",
                names, ev, pubs, new HashSet<>(), coords, times);
    }
}
