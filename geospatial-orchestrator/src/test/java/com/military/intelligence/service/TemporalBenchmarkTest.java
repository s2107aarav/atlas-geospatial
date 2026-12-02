package com.military.intelligence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 15: Allen-relation accuracy on fixture v1. Pure math — bar is 1.0.
 */
class TemporalBenchmarkTest {

    @SuppressWarnings("unchecked")
    @Test
    void accuracyOnFixtureV1() throws Exception {
        Map<String, Object> root;
        try (InputStream in = getClass().getResourceAsStream("/benchmarks/temporal_bench_v1.json")) {
            assertNotNull(in, "fixture missing from test resources");
            root = new ObjectMapper().readValue(in, new TypeReference<Map<String, Object>>() {});
        }
        List<Map<String, Object>> pairs = (List<Map<String, Object>>) root.get("pairs");
        int correct = 0;
        List<String> misses = new ArrayList<>();
        for (Map<String, Object> p : pairs) {
            List<Number> a = (List<Number>) p.get("a");
            List<Number> b = (List<Number>) p.get("b");
            String got = TemporalService.relate(
                    new TemporalService.Interval(a.get(0).longValue(), a.get(1).longValue()),
                    new TemporalService.Interval(b.get(0).longValue(), b.get(1).longValue()));
            if (got.equals(p.get("expected"))) correct++;
            else misses.add(a + " vs " + b + " -> " + got + " (want " + p.get("expected") + ")");
        }
        double acc = (double) correct / pairs.size();
        System.out.println("TEMPORAL_BENCH_V1 accuracy=" + acc + " (" + correct + "/" + pairs.size() + ")");
        assertEquals(1.0, acc, "misses: " + misses);
    }
}
