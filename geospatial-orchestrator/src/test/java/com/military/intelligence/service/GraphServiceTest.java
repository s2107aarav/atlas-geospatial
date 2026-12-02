package com.military.intelligence.service;

import com.military.intelligence.domain.ResolvedEntity;
import com.military.intelligence.domain.TimelineEvent;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GraphServiceTest {

    private static final long DAY = 86_400_000L;
    private static final long T0 = 1_714_000_000_000L;

    private static ResolvedEntity ent(String name) {
        ResolvedEntity e = new ResolvedEntity();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(UUID.randomUUID());
        e.setKind("FACILITY");
        e.setCanonicalName(name);
        e.setAliases(new HashSet<>());
        e.setResolution("UNRESOLVED");
        return e;
    }

    private static TimelineEvent evt(String title, Long at, String prec) {
        TimelineEvent e = new TimelineEvent();
        e.setId(UUID.randomUUID());
        e.setTitle(title);
        e.setObservedAt(at == null ? null : new Timestamp(at));
        e.setTimePrecision(prec);
        return e;
    }

    private static Map<String, Object> hyp(String stmt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", UUID.randomUUID());
        m.put("statement", stmt);
        m.put("status", "OPEN");
        return m;
    }

    private static Map<String, Object> ev(String type, String pub) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", UUID.randomUUID());
        m.put("sourceType", type);
        m.put("strength", "THIRD_PARTY_REPORT");
        m.put("publisher", pub);
        return m;
    }

    private static Map<String, String> link(String from, String to, String label) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        m.put("label", label);
        m.put("analyst", null);
        return m;
    }

    private GraphService serviceWithRealMatcher() {
        EntityMatchService match = new EntityMatchService(
                Mockito.mock(com.military.intelligence.repository.ResolvedEntityRepository.class));
        return new GraphService(match);
    }

    @Test
    void storedEdgesCarryExplanations() {
        GraphService g = serviceWithRealMatcher();
        ResolvedEntity e = ent("Quarry");
        TimelineEvent t = evt("Clearing", T0, "day");
        Map<String, Object> h = hyp("Expansion happened");
        Map<String, Object> v = ev("DOCUMENT", "Watch");
        GraphService.GraphData d = new GraphService.GraphData(
                List.of(e), List.of(t), List.of(h), List.of(v),
                List.of(link(e.getId().toString(), v.get("id").toString(), "MENTIONS")),
                List.of(link(t.getId().toString(), v.get("id").toString(), "SUPPORTS")),
                List.of(link(h.get("id").toString(), v.get("id").toString(), "SUPPORTS")));
        var edges = g.storedEdges(d);
        assertEquals(3, edges.size());
        for (var ed : edges) {
            assertEquals("stored", ed.get("origin"));
            assertTrue(String.valueOf(ed.get("explanation")).contains("stored link row"));
        }
    }

    @Test
    void pathsFindsExplainedChains() {
        Map<String, Object> graph = new HashMap<>();
        graph.put("nodes", List.of());
        List<Map<String, Object>> edges = new ArrayList<>();
        edges.add(GraphService.edge("A", "B", "SUPPORTS", "stored", "row", null));
        edges.add(GraphService.edge("B", "C", "SAME_EVENT", "computed", "share 2 rows", Map.of("sharedEvidence", 2)));
        edges.add(GraphService.edge("A", "C", "MENTIONS", "stored", "row", null));
        graph.put("edges", edges);

        var paths = GraphService.paths(graph, "A", "C", 3);
        assertEquals(2, paths.size());
        assertTrue(paths.stream().anyMatch(p -> p.size() == 1));
        assertTrue(paths.stream().anyMatch(p -> p.size() == 2
                && "SAME_EVENT".equals(p.get(1).get("label"))));
        // depth cap respected
        assertTrue(GraphService.paths(graph, "A", "C", 1).stream().allMatch(p -> p.size() == 1));
        // no path
        assertTrue(GraphService.paths(graph, "C", "A", 3).isEmpty());
    }

    @Test
    void expandReturnsNeighborhood() {
        Map<String, Object> graph = new HashMap<>();
        List<Map<String, Object>> nodes = new ArrayList<>();
        nodes.add(Map.of("id", "A", "kind", "HYPOTHESIS"));
        nodes.add(Map.of("id", "B", "kind", "EVIDENCE"));
        nodes.add(Map.of("id", "C", "kind", "EVIDENCE"));
        nodes.add(Map.of("id", "D", "kind", "ENTITY"));
        graph.put("nodes", nodes);
        List<Map<String, Object>> edges = new ArrayList<>();
        edges.add(GraphService.edge("A", "B", "SUPPORTS", "stored", "row", null));
        edges.add(GraphService.edge("C", "D", "MENTIONS", "stored", "row", null));
        graph.put("edges", edges);

        var sub = GraphService.expand(graph, "A");
        assertEquals(1, ((List<?>) sub.get("edges")).size());
        assertEquals(2, ((List<?>) sub.get("nodes")).size());
    }

    @Test
    void computedTemporalAndSameEventEdges() {
        // Mock matcher: contexts carry no coords (spatial abstains), real temporal math below.
        EntityMatchService match = Mockito.mock(EntityMatchService.class);
        GraphService g = new GraphService(match);
        TimelineEvent t1 = evt("Before", T0, "day");
        TimelineEvent t2 = evt("After", T0 + 10 * DAY, "day");
        TimelineEvent t3 = evt("Overlap", T0 + 12 * 3600_000L, "day");
        Map<String, Object> v1 = ev("DOCUMENT", "A");
        Map<String, Object> v2 = ev("DOCUMENT", "B");
        GraphService.GraphData d = new GraphService.GraphData(
                List.of(), List.of(t1, t2, t3), List.of(), List.of(v1, v2),
                List.of(),
                List.of(link(t1.getId().toString(), v1.get("id").toString(), "SUPPORTS"),
                        link(t2.getId().toString(), v1.get("id").toString(), "SUPPORTS")),
                List.of());
        var edges = g.computedEdges(d, Map.of());
        Map<String, List<String>> byPair = new HashMap<>();
        for (var e : edges) {
            byPair.computeIfAbsent(e.get("from") + ">" + e.get("to"), k -> new ArrayList<>())
                    .add(String.valueOf(e.get("label")));
            assertEquals("computed", e.get("origin"));
            assertNotNull(e.get("explanation"));
        }
        // t1/t2 share evidence v1 AND are temporally BEFORE
        assertTrue(byPair.get(t1.getId() + ">" + t2.getId()).contains("BEFORE"));
        assertTrue(byPair.get(t1.getId() + ">" + t2.getId()).contains("SAME_EVENT"));
        // t1/t3 overlap (day windows starting 12h apart)
        assertTrue(byPair.get(t1.getId() + ">" + t3.getId()).contains("OVERLAPS"));
    }

    @Test
    void corroboratesNeedsDistinctPublishers() {
        EntityMatchService match = Mockito.mock(EntityMatchService.class);
        GraphService g = new GraphService(match);
        Map<String, Object> h = hyp("H1");
        Map<String, Object> v1 = ev("DOCUMENT", "Watch");
        Map<String, Object> v2 = ev("DOCUMENT", "Operator");
        Map<String, Object> v3 = ev("DOCUMENT", "Watch");
        GraphService.GraphData d = new GraphService.GraphData(
                List.of(), List.of(), List.of(h), List.of(v1, v2, v3),
                List.of(), List.of(),
                List.of(link(h.get("id").toString(), v1.get("id").toString(), "SUPPORTS"),
                        link(h.get("id").toString(), v2.get("id").toString(), "SUPPORTS"),
                        link(h.get("id").toString(), v3.get("id").toString(), "SUPPORTS")));
        var edges = g.computedEdges(d, Map.of());
        var corr = edges.stream().filter(e -> "CORROBORATES".equals(e.get("label"))).toList();
        // v1×v2 and v2×v3 (distinct publishers); v1×v3 shares a publisher
        assertEquals(2, corr.size());
        assertTrue(corr.stream().noneMatch(e ->
                (e.get("from").equals(v1.get("id")) && e.get("to").equals(v3.get("id")))
                || (e.get("from").equals(v3.get("id")) && e.get("to").equals(v1.get("id")))));
        var e = corr.get(0);
        assertTrue(String.valueOf(e.get("explanation")).contains("Watch"));
    }
}
