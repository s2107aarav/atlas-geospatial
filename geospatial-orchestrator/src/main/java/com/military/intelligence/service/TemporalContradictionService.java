package com.military.intelligence.service;

import com.military.intelligence.domain.TimelineEvent;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * temporal contradictions, computed live, surfaced never resolved.
 *
 * Checks (all deterministic, all explained, none mutating):
 * - COVERAGE_MISMATCH: event interval whose linked observations ALL fall
 *   outside [start-margin, end+margin] (margin = max(7d, interval length)).
 * - IMPOSSIBLE_COLOCATION: FACILITY/LOCATION entity with two linked
 *   observations ≤24h apart but >1000km apart (immobile by definition).
 * - REPORT_BEFORE_EVENT: evidence report_time more than 24h before its own
 *   event_time (chronology violation; classic recycled-content flag).
 * - SHARED_EVIDENCE_SPLIT: two events sharing evidence with disjoint
 *   intervals (possible conflated event, data-quality flag).
 *
 * Findings are stateless (deterministic UUIDv5 ids) and always OPEN. There
 * is deliberately no status mutation API: the analyst resolves by editing
 * evidence/events, and the finding disappears when the data agrees.
 */
@Service
public class TemporalContradictionService {

    static final long DAY_MS = 86_400_000L;
    static final double COLOCATION_KM = 1000.0;
    static final long COLOCATION_WINDOW_MS = DAY_MS;

    public record EvPoint(UUID evidenceId, Long timeMs, Double lat, Double lon,
                          Long eventTimeMs, Long reportTimeMs, String publisher) {}

    public record CaseData(List<TimelineEvent> events,
                           Map<UUID, List<UUID>> eventEvidence,
                           Map<UUID, EvPoint> evidence,
                           List<Map<String, Object>> entities,
                           Map<UUID, List<UUID>> entityEvidence) {}

    public record Finding(String id, String type, List<Map<String, String>> subjects,
                          String explanation, Map<String, Object> inputs, String status) {}

    @PersistenceContext
    private EntityManager entityManager;

    // ---- pure analysis ----

    public List<Finding> analyze(CaseData d) {
        List<Finding> out = new ArrayList<>();
        out.addAll(coverage(d));
        out.addAll(colocation(d));
        out.addAll(reportInversion(d));
        out.addAll(sharedSplit(d));
        return out;
    }

    static String fid(String type, String... parts) {
        String base = type + "|" + String.join("|", parts);
        return UUID.nameUUIDFromBytes(base.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    static Map<String, String> subj(String kind, UUID id, String label) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("id", id.toString());
        m.put("label", label);
        return m;
    }

    List<Finding> coverage(CaseData d) {
        List<Finding> out = new ArrayList<>();
        for (TimelineEvent e : d.events()) {
            TemporalService.Interval iv = TemporalService.intervalOf(e);
            if (iv == null) continue;
            List<UUID> evids = d.eventEvidence().getOrDefault(e.getId(), List.of());
            if (evids.isEmpty()) continue; // GapService owns the zero-link case
            long margin = Math.max(7 * DAY_MS, iv.end() - iv.start());
            List<Long> times = new ArrayList<>();
            for (UUID vid : evids) {
                EvPoint p = d.evidence().get(vid);
                if (p != null && p.timeMs() != null) times.add(p.timeMs());
            }
            if (times.isEmpty()) continue; // undated links: unknown, not contradiction
            boolean anyInside = times.stream().anyMatch(t -> t >= iv.start() - margin && t <= iv.end() + margin);
            if (!anyInside) {
                Map<String, Object> inputs = new LinkedHashMap<>();
                inputs.put("interval", "[" + iv.start() + "," + iv.end() + "]");
                inputs.put("marginMs", margin);
                inputs.put("observationTimes", times);
                out.add(new Finding(
                        fid("COVERAGE_MISMATCH", e.getId().toString()),
                        "COVERAGE_MISMATCH",
                        List.of(subj("EVENT", e.getId(), e.getTitle())),
                        "event alleged in its interval but all " + times.size()
                        + " linked observation(s) fall outside [start-margin, end+margin]; "
                        + "either the dates or the links are wrong",
                        inputs, "OPEN"));
            }
        }
        return out;
    }

    List<Finding> colocation(CaseData d) {
        List<Finding> out = new ArrayList<>();
        for (Map<String, Object> ent : d.entities()) {
            String kind = String.valueOf(ent.get("kind"));
            if (!("FACILITY".equals(kind) || "LOCATION".equals(kind))) continue;
            UUID eid = (UUID) ent.get("id");
            List<EvPoint> pts = new ArrayList<>();
            for (UUID vid : d.entityEvidence().getOrDefault(eid, List.of())) {
                EvPoint p = d.evidence().get(vid);
                if (p == null || p.timeMs() == null) continue;
                pts.add(p);
            }
            for (int i = 0; i < pts.size(); i++) {
                for (int j = i + 1; j < pts.size(); j++) {
                    EvPoint a = pts.get(i), b = pts.get(j);
                    if (a.lat() == null || b.lat() == null) continue;
                    long dt = Math.abs(a.timeMs() - b.timeMs());
                    if (dt > COLOCATION_WINDOW_MS) continue;
                    double km = EntityMatchService.haversineKm(a.lat(), a.lon(), b.lat(), b.lon());
                    if (km > COLOCATION_KM) {
                        Map<String, Object> inputs = new LinkedHashMap<>();
                        inputs.put("km", Math.round(km * 10.0) / 10.0);
                        inputs.put("dtHours", Math.round(dt / 36000.0) / 100.0);
                        inputs.put("evidenceA", a.evidenceId().toString());
                        inputs.put("evidenceB", b.evidenceId().toString());
                        out.add(new Finding(
                                fid("IMPOSSIBLE_COLOCATION", eid.toString(),
                                        a.evidenceId().toString(), b.evidenceId().toString()),
                                "IMPOSSIBLE_COLOCATION",
                                List.of(subj("ENTITY", eid, String.valueOf(ent.get("name"))),
                                        subj("EVIDENCE", a.evidenceId(), "observation A"),
                                        subj("EVIDENCE", b.evidenceId(), "observation B")),
                                "immobile " + kind + " observed " + Math.round(km)
                                + " km apart within " + (dt / 3600000) + "h; one of the "
                                + "observations (or the entity link) is wrong",
                                inputs, "OPEN"));
                    }
                }
            }
        }
        return out;
    }

    List<Finding> reportInversion(CaseData d) {
        List<Finding> out = new ArrayList<>();
        for (EvPoint p : d.evidence().values()) {
            if (p.eventTimeMs() == null || p.reportTimeMs() == null) continue;
            if (p.reportTimeMs() < p.eventTimeMs() - DAY_MS) {
                Map<String, Object> inputs = new LinkedHashMap<>();
                inputs.put("eventTime", p.eventTimeMs());
                inputs.put("reportTime", p.reportTimeMs());
                inputs.put("publisher", p.publisher());
                out.add(new Finding(
                        fid("REPORT_BEFORE_EVENT", p.evidenceId().toString()),
                        "REPORT_BEFORE_EVENT",
                        List.of(subj("EVIDENCE", p.evidenceId(),
                                p.publisher() == null ? "evidence" : p.publisher())),
                        "reported more than 24h before the depicted occurrence — "
                        + "recycled/antedated content until proven otherwise",
                        inputs, "OPEN"));
            }
        }
        return out;
    }

    List<Finding> sharedSplit(CaseData d) {
        List<Finding> out = new ArrayList<>();
        Map<UUID, TemporalService.Interval> ivs = new HashMap<>();
        for (TimelineEvent e : d.events()) {
            TemporalService.Interval iv = TemporalService.intervalOf(e);
            if (iv != null) ivs.put(e.getId(), iv);
        }
        List<TimelineEvent> dated = d.events().stream().filter(e -> ivs.containsKey(e.getId())).toList();
        for (int i = 0; i < dated.size(); i++) {
            for (int j = i + 1; j < dated.size(); j++) {
                TimelineEvent a = dated.get(i), b = dated.get(j);
                Set<UUID> shared = new HashSet<>(d.eventEvidence().getOrDefault(a.getId(), List.of()));
                shared.retainAll(d.eventEvidence().getOrDefault(b.getId(), List.of()));
                if (shared.isEmpty()) continue;
                String rel = TemporalService.relate(ivs.get(a.getId()), ivs.get(b.getId()));
                if ("BEFORE".equals(rel) || "AFTER".equals(rel)) {
                    Map<String, Object> inputs = new LinkedHashMap<>();
                    inputs.put("relation", rel);
                    inputs.put("sharedEvidence", shared.size());
                    out.add(new Finding(
                            fid("SHARED_EVIDENCE_SPLIT", a.getId().toString(), b.getId().toString()),
                            "SHARED_EVIDENCE_SPLIT",
                            List.of(subj("EVENT", a.getId(), a.getTitle()),
                                    subj("EVENT", b.getId(), b.getTitle())),
                            "same evidence supports temporally " + rel + " events — "
                            + "possibly one conflated event that should be split",
                            inputs, "OPEN"));
                }
            }
        }
        return out;
    }

    // ---- DB loader ----

    @SuppressWarnings("unchecked")
    public CaseData load(UUID iid) {
        List<TimelineEvent> events = new ArrayList<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                "SELECT id, title, observed_at, time_precision FROM event WHERE investigation_id = :iid")
                .setParameter("iid", iid).getResultList()) {
            TimelineEvent e = new TimelineEvent();
            e.setId((UUID) r[0]);
            e.setTitle(String.valueOf(r[1]));
            e.setObservedAt((Timestamp) r[2]);
            e.setTimePrecision(r[3] == null ? "unknown" : String.valueOf(r[3]));
            events.add(e);
        }
        Map<UUID, List<UUID>> eventEvidence = linkMap(
                "SELECT event_id, evidence_id FROM event_evidence WHERE event_id IN "
                + "(SELECT id FROM event WHERE investigation_id = :iid)", iid);
        Map<UUID, List<UUID>> entityEvidence = linkMap(
                "SELECT entity_id, evidence_id FROM entity_evidence WHERE entity_id IN "
                + "(SELECT id FROM entity WHERE investigation_id = :iid)", iid);
        Set<UUID> allEv = new HashSet<>();
        eventEvidence.values().forEach(allEv::addAll);
        entityEvidence.values().forEach(allEv::addAll);
        Map<UUID, EvPoint> evidence = new HashMap<>();
        Map<UUID, UUID> evTerrain = new HashMap<>();
        if (!allEv.isEmpty()) {
            for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                    "SELECT id, observed_at, event_time, report_time, publisher, tactical_terrain_id "
                    + "FROM evidence WHERE id IN (:ids)")
                    .setParameter("ids", new ArrayList<>(allEv)).getResultList()) {
                UUID id = (UUID) r[0];
                Long obs = r[1] == null ? null : ((Timestamp) r[1]).getTime();
                Long evt = r[2] == null ? null : ((Timestamp) r[2]).getTime();
                Long rep = r[3] == null ? null : ((Timestamp) r[3]).getTime();
                Long t = obs != null ? obs : evt;
                evidence.put(id, new EvPoint(id, t, null, null, evt, rep,
                        r[4] == null ? null : String.valueOf(r[4])));
                if (r[5] != null) evTerrain.put(id, (UUID) r[5]);
            }
            if (!evTerrain.isEmpty()) {
                Map<UUID, double[]> coords = new HashMap<>();
                for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                        "SELECT id, latitude, longitude FROM tactical_terrain WHERE id IN (:ids)")
                        .setParameter("ids", new ArrayList<>(new HashSet<>(evTerrain.values()))).getResultList()) {
                    coords.put((UUID) r[0],
                            new double[]{((Number) r[1]).doubleValue(), ((Number) r[2]).doubleValue()});
                }
                for (Map.Entry<UUID, UUID> en : evTerrain.entrySet()) {
                    double[] c = coords.get(en.getValue());
                    if (c != null) {
                        EvPoint p = evidence.get(en.getKey());
                        evidence.put(en.getKey(), new EvPoint(
                                p.evidenceId(), p.timeMs(), c[0], c[1],
                                p.eventTimeMs(), p.reportTimeMs(), p.publisher()));
                    }
                }
            }
        }
        List<Map<String, Object>> entities = new ArrayList<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(
                "SELECT id, kind, canonical_name FROM entity WHERE investigation_id = :iid")
                .setParameter("iid", iid).getResultList()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("kind", String.valueOf(r[1]));
            m.put("name", String.valueOf(r[2]));
            entities.add(m);
        }
        return new CaseData(events, eventEvidence, evidence, entities, entityEvidence);
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, List<UUID>> linkMap(String sql, UUID iid) {
        Map<UUID, List<UUID>> out = new HashMap<>();
        for (Object[] r : (List<Object[]>) entityManager.createNativeQuery(sql)
                .setParameter("iid", iid).getResultList()) {
            out.computeIfAbsent((UUID) r[0], k -> new ArrayList<>()).add((UUID) r[1]);
        }
        return out;
    }

    public List<Map<String, Object>> analyze(UUID iid) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Finding f : analyze(load(iid))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", f.id());
            m.put("type", f.type());
            m.put("subjects", f.subjects());
            m.put("explanation", f.explanation());
            m.put("inputs", f.inputs());
            m.put("status", f.status());
            out.add(m);
        }
        return out;
    }
}
