package com.military.intelligence.service;

import com.military.intelligence.domain.ResolvedEntity;
import com.military.intelligence.domain.TimelineEvent;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

/**
 * investigation graph with stored AND computed edges.
 *
 * Stored edges (origin=stored): every row in entity_evidence, event_evidence,
 * hypothesis_evidence — the original no-row-no-edge guarantee, now with
 * per-edge explanations naming the source row.
 *
 * Computed edges (origin=computed): derived deterministically from stored
 * rows only — SAME_ENTITY (joint match grade), SAME_EVENT (shared evidence),
 * SAME_SITE / LOCATED_NEAR (haversine over linked coordinates),
 * BEFORE/AFTER/OVERLAPS/DURING/CONTAINS/EQUALS (Allen intervals),
 * CORROBORATES (distinct publishers, same SUPPORTS stance). Every computed
 * edge carries the calculation in `explanation` + `inputs`. Nothing is
 * emitted without stored rows behind it.
 */
@Service
public class GraphService {

    static final int EDGE_CAP = 200;

    @PersistenceContext
    private EntityManager entityManager;

    private final EntityMatchService match;

    public GraphService(EntityMatchService match) {
        this.match = match;
    }

    // ---- loaded data (DB boundary) ----

    public record GraphData(
            List<ResolvedEntity> entities,
            List<TimelineEvent> events,
            List<Map<String, Object>> hypotheses,
            List<Map<String, Object>> evidence,
            List<Map<String, String>> entityLinks,
            List<Map<String, String>> eventLinks,
            List<Map<String, String>> hypLinks) {}

    @SuppressWarnings("unchecked")
    public GraphData loadData(UUID iid) {
        List<ResolvedEntity> entities = new ArrayList<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                "SELECT id, kind, canonical_name, resolution FROM entity WHERE investigation_id = :iid")
                .setParameter("iid", iid).getResultList()) {
            ResolvedEntity e = new ResolvedEntity();
            e.setId((UUID) r[0]);
            e.setInvestigationId(iid);
            e.setKind(String.valueOf(r[1]));
            e.setCanonicalName(String.valueOf(r[2]));
            e.setResolution(r[3] == null ? "UNRESOLVED" : String.valueOf(r[3]));
            entities.add(e);
        }
        List<Object[]> aliasRows = entityManager.createNativeQuery(
                "SELECT entity_id, alias FROM entity_alias WHERE entity_id IN "
                + "(SELECT id FROM entity WHERE investigation_id = :iid)")
                .setParameter("iid", iid).getResultList();
        Map<UUID, Set<String>> aliases = new HashMap<>();
        for (Object[] r : aliasRows) {
            aliases.computeIfAbsent((UUID) r[0], k -> new HashSet<>()).add(String.valueOf(r[1]));
        }
        for (ResolvedEntity e : entities) e.setAliases(aliases.getOrDefault(e.getId(), new HashSet<>()));

        List<TimelineEvent> events = new ArrayList<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                "SELECT id, title, observed_at, time_precision FROM event WHERE investigation_id = :iid")
                .setParameter("iid", iid).getResultList()) {
            TimelineEvent e = new TimelineEvent();
            e.setId((UUID) r[0]);
            e.setInvestigationId(iid);
            e.setTitle(String.valueOf(r[1]));
            e.setObservedAt((Timestamp) r[2]);
            e.setTimePrecision(r[3] == null ? "unknown" : String.valueOf(r[3]));
            events.add(e);
        }
        List<Map<String, Object>> hyps = new ArrayList<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                "SELECT id, statement, status FROM hypothesis WHERE investigation_id = :iid")
                .setParameter("iid", iid).getResultList()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("statement", String.valueOf(r[1]));
            m.put("status", String.valueOf(r[2]));
            hyps.add(m);
        }
        List<Map<String, Object>> evs = new ArrayList<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                "SELECT id, source_type, strength, publisher FROM evidence WHERE investigation_id = :iid")
                .setParameter("iid", iid).getResultList()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("sourceType", String.valueOf(r[1]));
            m.put("strength", r[2] == null ? null : String.valueOf(r[2]));
            m.put("publisher", r[3] == null ? null : String.valueOf(r[3]));
            evs.add(m);
        }
        return new GraphData(entities, events, hyps, evs,
                links("SELECT entity_id, evidence_id, relation, analyst FROM entity_evidence WHERE entity_id IN "
                        + "(SELECT id FROM entity WHERE investigation_id = :iid)", iid),
                links("SELECT event_id, evidence_id, role, NULL FROM event_evidence WHERE event_id IN "
                        + "(SELECT id FROM event WHERE investigation_id = :iid)", iid),
                links("SELECT hypothesis_id, evidence_id, stance, analyst FROM hypothesis_evidence WHERE hypothesis_id IN "
                        + "(SELECT id FROM hypothesis WHERE investigation_id = :iid)", iid));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, String>> links(String sql, UUID iid) {
        List<Map<String, String>> out = new ArrayList<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(sql)
                .setParameter("iid", iid).getResultList()) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("from", String.valueOf(r[0]));
            m.put("to", String.valueOf(r[1]));
            m.put("label", String.valueOf(r[2]));
            m.put("analyst", r[3] == null ? null : String.valueOf(r[3]));
            out.add(m);
        }
        return out;
    }

    // ---- edge builders (pure over GraphData) ----

    static Map<String, Object> edge(Object from, Object to, String label,
                                    String origin, String explanation, Map<String, Object> inputs) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("from", from);
        e.put("to", to);
        e.put("label", label);
        e.put("origin", origin);
        e.put("explanation", explanation);
        if (inputs != null) e.put("inputs", inputs);
        return e;
    }

    List<Map<String, Object>> storedEdges(GraphData d) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, String> l : d.entityLinks()) {
            out.add(edge(l.get("from"), l.get("to"), l.get("label"), "stored",
                    "stored link row entity_evidence(relation=" + l.get("label")
                    + (l.get("analyst") == null ? "" : ", analyst=" + l.get("analyst")) + ")", null));
        }
        for (Map<String, String> l : d.eventLinks()) {
            out.add(edge(l.get("from"), l.get("to"), l.get("label"), "stored",
                    "stored link row event_evidence(role=" + l.get("label") + ")", null));
        }
        for (Map<String, String> l : d.hypLinks()) {
            out.add(edge(l.get("from"), l.get("to"), l.get("label"), "stored",
                    "stored link row hypothesis_evidence(stance=" + l.get("label")
                    + (l.get("analyst") == null ? "" : ", analyst=" + l.get("analyst")) + ")", null));
        }
        return out;
    }

    /** Computed edges. Instance method (uses match service); logic over data only. */
    List<Map<String, Object>> computedEdges(GraphData d) {
        return computedEdges(d, eventCoords(d));
    }

    /** DB-free variant: event coordinates supplied by the caller (tests). */
    List<Map<String, Object>> computedEdges(GraphData d, Map<UUID, List<double[]>> eventCoordMap) {
        List<Map<String, Object>> out = new ArrayList<>();

        // entity contexts once (coords/times/identifiers for spatial/temporal edges)
        Map<UUID, EntityMatchService.EntityContext> ctxs = new HashMap<>();
        for (ResolvedEntity e : d.entities()) {
            try {
                ctxs.put(e.getId(), match.loadContext(e));
            } catch (Exception ex) {
                // one bad entity must not kill the whole graph
            }
        }

        // SAME_ENTITY: joint grade CONFIRMED/PROBABLE
        for (int i = 0; i < d.entities().size(); i++) {
            for (int j = i + 1; j < d.entities().size(); j++) {
                ResolvedEntity a = d.entities().get(i), b = d.entities().get(j);
                EntityMatchService.EntityContext ca = ctxs.get(a.getId()), cb = ctxs.get(b.getId());
                if (ca == null || cb == null) continue;
                EntityMatchService.MatchResult r = match.score(ca, cb);
                if (r.resolution().equals("CONFIRMED") || r.resolution().equals("PROBABLE")) {
                    Map<String, Object> inputs = new LinkedHashMap<>(r.breakdown());
                    out.add(edge(a.getId(), b.getId(), "SAME_ENTITY", "computed",
                            "joint match grade " + r.resolution() + ": " + String.join("; ", r.reasons()), inputs));
                }
                if (out.size() >= EDGE_CAP) break;
            }
        }

        // SAME_EVENT: shared evidence ids
        Map<UUID, Set<UUID>> eventEvs = new HashMap<>();
        for (Map<String, String> l : d.eventLinks()) {
            eventEvs.computeIfAbsent(UUID.fromString(l.get("from")), k -> new HashSet<>())
                    .add(UUID.fromString(l.get("to")));
        }
        List<TimelineEvent> evs = d.events();
        for (int i = 0; i < evs.size(); i++) {
            for (int j = i + 1; j < evs.size(); j++) {
                Set<UUID> shared = new HashSet<>(eventEvs.getOrDefault(evs.get(i).getId(), Set.of()));
                shared.retainAll(eventEvs.getOrDefault(evs.get(j).getId(), Set.of()));
                if (!shared.isEmpty()) {
                    Map<String, Object> inputs = Map.of("sharedEvidence", shared.size());
                    out.add(edge(evs.get(i).getId(), evs.get(j).getId(), "SAME_EVENT", "computed",
                            "share " + shared.size() + " evidence row(s): " + shortId(shared.iterator().next()), inputs));
                }
            }
        }

        // Temporal edges over dated events
        for (int i = 0; i < evs.size(); i++) {
            for (int j = i + 1; j < evs.size(); j++) {
                TemporalService.Interval a = TemporalService.intervalOf(evs.get(i));
                TemporalService.Interval b = TemporalService.intervalOf(evs.get(j));
                if (a == null || b == null) continue;
                String rel = TemporalService.relate(a, b);
                Map<String, Object> inputs = new LinkedHashMap<>();
                inputs.put("a", "[" + a.start() + "," + a.end() + "]");
                inputs.put("b", "[" + b.start() + "," + b.end() + "]");
                out.add(edge(evs.get(i).getId(), evs.get(j).getId(), rel, "computed",
                        "Allen relation " + rel + " over precision-expanded intervals", inputs));
            }
        }

        // SAME_SITE (entity-entity ≤1km) and LOCATED_NEAR (entity-event ≤25km)
        List<ResolvedEntity> ents = d.entities();
        for (int i = 0; i < ents.size(); i++) {
            for (int j = i + 1; j < ents.size(); j++) {
                Double km = minCoordKm(ctxs.get(ents.get(i).getId()), ctxs.get(ents.get(j).getId()));
                if (km != null && km <= 1.0) {
                    out.add(edge(ents.get(i).getId(), ents.get(j).getId(), "SAME_SITE", "computed",
                            String.format("linked observations %.2f km apart (≤1 km)", km),
                            Map.of("km", Math.round(km * 100.0) / 100.0)));
                }
            }
        }
        Map<UUID, List<double[]>> eventCoords = eventCoordMap;
        for (ResolvedEntity e : ents) {
            EntityMatchService.EntityContext c = ctxs.get(e.getId());
            if (c == null) continue;
            for (TimelineEvent ev : evs) {
                Double km = minKmBetween(c.coords(), eventCoords.getOrDefault(ev.getId(), List.of()));
                if (km != null && km <= 25.0) {
                    out.add(edge(e.getId(), ev.getId(), "LOCATED_NEAR", "computed",
                            String.format("entity↔event observations %.1f km apart (≤25 km)", km),
                            Map.of("km", Math.round(km * 10.0) / 10.0)));
                }
            }
        }

        // CORROBORATES: two SUPPORTS evidences, distinct publishers, same hypothesis
        Map<UUID, List<Map<String, String>>> byHyp = new HashMap<>();
        for (Map<String, String> l : d.hypLinks()) {
            if ("SUPPORTS".equals(l.get("label"))) {
                byHyp.computeIfAbsent(UUID.fromString(l.get("from")), k -> new ArrayList<>()).add(l);
            }
        }
        Map<String, String> pubs = new HashMap<>();
        for (Map<String, Object> e : d.evidence()) {
            if (e.get("publisher") != null) pubs.put(String.valueOf(e.get("id")), String.valueOf(e.get("publisher")));
        }
        Map<String, String> hypStmt = new HashMap<>();
        for (Map<String, Object> h : d.hypotheses()) hypStmt.put(String.valueOf(h.get("id")), String.valueOf(h.get("statement")));
        for (Map.Entry<UUID, List<Map<String, String>>> en : byHyp.entrySet()) {
            List<Map<String, String>> sup = en.getValue();
            for (int i = 0; i < sup.size(); i++) {
                for (int j = i + 1; j < sup.size(); j++) {
                    String p1 = pubs.get(sup.get(i).get("to")), p2 = pubs.get(sup.get(j).get("to"));
                    if (p1 != null && p2 != null && !p1.equals(p2)) {
                        String stmt = hypStmt.getOrDefault(String.valueOf(en.getKey()), "");
                        out.add(edge(sup.get(i).get("to"), sup.get(j).get("to"), "CORROBORATES", "computed",
                                "independent publishers (" + p1 + " × " + p2 + ") both SUPPORT hypothesis: "
                                + trunc(stmt, 80), null));
                    }
                }
            }
        }
        return out;
    }

    private Double minCoordKm(EntityMatchService.EntityContext a, EntityMatchService.EntityContext b) {
        if (a == null || b == null) return null;
        return minKmBetween(a.coords(), b.coords());
    }

    static Double minKmBetween(List<double[]> a, List<double[]> b) {
        if (a == null || a.isEmpty() || b == null || b.isEmpty()) return null;
        double m = Double.MAX_VALUE;
        for (double[] p : a) {
            for (double[] q : b) {
                m = Math.min(m, EntityMatchService.haversineKm(p[0], p[1], q[0], q[1]));
            }
        }
        return m;
    }

    /** Event → linked terrain coords (for SAME_SITE/LOCATED_NEAR). DB-backed. */
    @SuppressWarnings("unchecked")
    Map<UUID, List<double[]>> eventCoords(GraphData d) {
        Map<UUID, List<double[]>> out = new HashMap<>();
        if (d.events().isEmpty()) return out;
        Map<UUID, Set<UUID>> evToEvids = new HashMap<>();
        for (Map<String, String> l : d.eventLinks()) {
            evToEvids.computeIfAbsent(UUID.fromString(l.get("from")), k -> new HashSet<>())
                    .add(UUID.fromString(l.get("to")));
        }
        Set<UUID> allEv = new HashSet<>();
        evToEvids.values().forEach(allEv::addAll);
        if (allEv.isEmpty()) return out;
        Map<UUID, UUID> evToTerrain = new HashMap<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                "SELECT id, tactical_terrain_id FROM evidence WHERE id IN (:ids)")
                .setParameter("ids", new ArrayList<>(allEv)).getResultList()) {
            if (r[1] != null) evToTerrain.put((UUID) r[0], (UUID) r[1]);
        }
        Set<UUID> terrains = new HashSet<>(evToTerrain.values());
        Map<UUID, double[]> coordByTerrain = new HashMap<>();
        if (!terrains.isEmpty()) {
            for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                    "SELECT id, latitude, longitude FROM tactical_terrain WHERE id IN (:ids)")
                    .setParameter("ids", new ArrayList<>(terrains)).getResultList()) {
                coordByTerrain.put((UUID) r[0],
                        new double[]{((Number) r[1]).doubleValue(), ((Number) r[2]).doubleValue()});
            }
        }
        for (Map.Entry<UUID, Set<UUID>> en : evToEvids.entrySet()) {
            List<double[]> pts = new ArrayList<>();
            for (UUID evid : en.getValue()) {
                UUID t = evToTerrain.get(evid);
                if (t != null && coordByTerrain.containsKey(t)) pts.add(coordByTerrain.get(t));
            }
            if (!pts.isEmpty()) out.put(en.getKey(), pts);
        }
        return out;
    }

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }

    private static String trunc(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    // ---- public API ----

    /** Full graph: stored + computed edges, nodes, policy. Shape-compatible with v1. */
    public Map<String, Object> graph(UUID investigationId) {
        GraphData d = loadData(investigationId);
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (ResolvedEntity e : d.entities()) {
            nodes.add(Map.of("id", e.getId(), "kind", "ENTITY",
                    "label", e.getKind() + ": " + e.getCanonicalName(),
                    "resolution", e.getResolution() == null ? "UNRESOLVED" : e.getResolution()));
        }
        for (TimelineEvent e : d.events()) {
            nodes.add(Map.of("id", e.getId(), "kind", "EVENT", "label", e.getTitle()));
        }
        for (Map<String, Object> h : d.hypotheses()) {
            String stmt = String.valueOf(h.get("statement"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.get("id"));
            m.put("kind", "HYPOTHESIS");
            m.put("label", trunc(stmt, 60));
            m.put("status", h.get("status"));
            nodes.add(m);
        }
        for (Map<String, Object> e : d.evidence()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.get("id"));
            m.put("kind", "EVIDENCE");
            m.put("label", String.valueOf(e.get("sourceType")));
            nodes.add(m);
        }
        List<Map<String, Object>> edges = new ArrayList<>(storedEdges(d));
        List<Map<String, Object>> computed = computedEdges(d);
        boolean truncated = computed.size() > EDGE_CAP;
        if (truncated) computed = computed.subList(0, EDGE_CAP);
        edges.addAll(computed);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodes", nodes);
        out.put("edges", edges);
        out.put("policy", "stored edges are join rows; computed edges show their calculation "
                + "in explanation/inputs; no stored rows behind an edge, no edge");
        out.put("computedTruncated", truncated);
        return out;
    }

    /** BFS paths between two nodes over stored+computed edges. Pure over graph(). */
    public static List<List<Map<String, Object>>> paths(Map<String, Object> graph,
                                                        String fromId, String toId, int maxDepth) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> edges = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());
        Map<String, List<Map<String, Object>>> adj = new HashMap<>();
        for (Map<String, Object> e : edges) {
            adj.computeIfAbsent(String.valueOf(e.get("from")), k -> new ArrayList<>()).add(e);
        }
        List<List<Map<String, Object>>> found = new ArrayList<>();
        Queue<List<Map<String, Object>>> q = new LinkedList<>();
        q.add(new ArrayList<>());
        int depth = Math.max(1, Math.min(maxDepth, 6));
        while (!q.isEmpty() && found.size() < 10) {
            List<Map<String, Object>> path = q.poll();
            if (path.size() >= depth) continue;
            String cur = path.isEmpty() ? fromId : String.valueOf(path.get(path.size() - 1).get("to"));
            for (Map<String, Object> e : adj.getOrDefault(cur, List.of())) {
                String nxt = String.valueOf(e.get("to"));
                if (path.stream().anyMatch(p -> String.valueOf(p.get("to")).equals(nxt))) continue;
                List<Map<String, Object>> np = new ArrayList<>(path);
                np.add(e);
                if (nxt.equals(toId)) {
                    found.add(np);
                } else if (np.size() < depth) {
                    q.add(np);
                }
            }
        }
        return found;
    }

    /** 1-hop neighborhood of a node. Pure over graph(). */
    public static Map<String, Object> expand(Map<String, Object> graph, String nodeId) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) graph.getOrDefault("nodes", List.of());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> edges = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());
        Set<String> keep = new HashSet<>();
        keep.add(nodeId);
        List<Map<String, Object>> sub = new ArrayList<>();
        for (Map<String, Object> e : edges) {
            if (String.valueOf(e.get("from")).equals(nodeId) || String.valueOf(e.get("to")).equals(nodeId)) {
                sub.add(e);
                keep.add(String.valueOf(e.get("from")));
                keep.add(String.valueOf(e.get("to")));
            }
        }
        List<Map<String, Object>> subNodes = new ArrayList<>();
        for (Map<String, Object> n : nodes) {
            if (keep.contains(String.valueOf(n.get("id")))) subNodes.add(n);
        }
        return Map.of("nodes", subNodes, "edges", sub);
    }
}
