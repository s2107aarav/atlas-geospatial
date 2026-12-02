package com.military.intelligence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.TimelineEvent;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 15: contradiction recall on fixture v1 (8 cases). Every expected
 * type must fire; no unexpected type may fire. Bar is 1.0 on both.
 */
class ContradictionBenchmarkTest {

    @SuppressWarnings("unchecked")
    @Test
    void recallOnFixtureV1() throws Exception {
        Map<String, Object> root;
        try (InputStream in = getClass().getResourceAsStream("/benchmarks/contradiction_bench_v1.json")) {
            assertNotNull(in, "fixture missing from test resources");
            root = new ObjectMapper().readValue(in, new TypeReference<Map<String, Object>>() {});
        }
        long day = ((Number) root.get("day")).longValue();
        long t0 = ((Number) root.get("t0")).longValue();
        List<Map<String, Object>> cases = (List<Map<String, Object>>) root.get("cases");
        int expectTotal = 0, foundExpected = 0, unexpected = 0;
        List<String> misses = new ArrayList<>();
        var svc = new TemporalContradictionService();
        for (Map<String, Object> c : cases) {
            Map<String, UUID> evIds = new HashMap<>();
            Map<UUID, TemporalContradictionService.EvPoint> evs = new HashMap<>();
            Map<String, Object> evDefs = (Map<String, Object>) c.getOrDefault("evidence", Map.of());
            for (var en : evDefs.entrySet()) {
                Map<String, Object> d = (Map<String, Object>) en.getValue();
                UUID id = UUID.randomUUID();
                evIds.put(en.getKey(), id);
                Long t = d.get("t") == null ? null : t0 + (long) (((Number) d.get("t")).doubleValue() * day);
                Long evt = d.get("event") == null ? null
                        : t0 + (long) (((Number) d.get("event")).doubleValue() * day);
                Long rep = d.get("report") == null ? null
                        : t0 + (long) (((Number) d.get("report")).doubleValue() * day);
                Double lat = d.get("lat") == null ? null : ((Number) d.get("lat")).doubleValue();
                Double lon = d.get("lon") == null ? null : ((Number) d.get("lon")).doubleValue();
                evs.put(id, new TemporalContradictionService.EvPoint(id, t, lat, lon, evt, rep, "bench"));
            }
            List<TimelineEvent> events = new ArrayList<>();
            Map<UUID, List<UUID>> eventEvidence = new HashMap<>();
            for (Map<String, Object> ed : (List<Map<String, Object>>) c.getOrDefault("events", List.of())) {
                TimelineEvent e = new TimelineEvent();
                e.setId(UUID.randomUUID());
                e.setTitle(String.valueOf(ed.get("title")));
                Number at = (Number) ed.get("at");
                e.setObservedAt(new Timestamp(t0 + (long) (at.doubleValue() * day)));
                e.setTimePrecision(String.valueOf(ed.get("prec")));
                events.add(e);
                List<UUID> links = new ArrayList<>();
                for (String k : (List<String>) ed.getOrDefault("links", List.of())) links.add(evIds.get(k));
                eventEvidence.put(e.getId(), links);
            }
            List<Map<String, Object>> entities = new ArrayList<>();
            Map<UUID, List<UUID>> entityEvidence = new HashMap<>();
            for (Map<String, Object> ed : (List<Map<String, Object>>) c.getOrDefault("entities", List.of())) {
                UUID eid = UUID.randomUUID();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", eid);
                m.put("kind", ed.get("kind"));
                m.put("name", ed.get("name"));
                entities.add(m);
                List<UUID> links = new ArrayList<>();
                for (String k : (List<String>) ed.getOrDefault("links", List.of())) links.add(evIds.get(k));
                entityEvidence.put(eid, links);
            }
            var data = new TemporalContradictionService.CaseData(
                    events, eventEvidence, evs, entities, entityEvidence);
            var got = svc.analyze(data).stream().map(TemporalContradictionService.Finding::type)
                    .collect(Collectors.toSet());
            List<String> want = (List<String>) c.getOrDefault("expected", List.of());
            for (String w : want) {
                expectTotal++;
                if (got.contains(w)) foundExpected++;
                else misses.add(c.get("name") + ": missing " + w + " (got " + got + ")");
            }
            for (String g : got) {
                if (!want.contains(g)) {
                    unexpected++;
                    misses.add(c.get("name") + ": unexpected " + g);
                }
            }
        }
        double recall = expectTotal == 0 ? 1.0 : (double) foundExpected / expectTotal;
        System.out.println("CONTRADICTION_BENCH_V1 recall=" + recall
                + " (" + foundExpected + "/" + expectTotal + "), false-positives=" + unexpected);
        for (String m : misses) System.out.println("  MISS " + m);
        assertEquals(1.0, recall, "misses: " + misses);
        assertEquals(0, unexpected, "false positives: " + misses);
    }
}
