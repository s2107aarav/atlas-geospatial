package com.military.intelligence.service;

import com.military.intelligence.domain.SourceRecord;
import com.military.intelligence.repository.SourceRecordRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * source reliability as an explicit, auditable system.
 *
 * Admiralty-style source grades (A reliable … F cannot be judged, NULL
 * ungraded) are set ONLY by analysts with a recorded reason — never
 * auto-computed. Track records (used / corroborated / contradicted) are
 * computed LIVE per case from stored hypothesis-evidence stances, so no
 * global counter can go stale. Ceilings cap confidence vocabulary
 * (HIGH/MODERATE/LOW capable), never probabilities. Every adjustment and
 * every ceiling carries its reasons.
 */
@Service
public class SourceReliabilityService {

    static final Set<String> GRADES = Set.of("A", "B", "C", "D", "E", "F");

    public record TrackRecord(int used, int corroborated, int contradicted) {}

    public record Ceiling(String ceiling, List<String> reasons) {}

    @PersistenceContext
    private EntityManager entityManager;

    private final SourceRecordRepository registry;

    public SourceReliabilityService(SourceRecordRepository registry) {
        this.registry = registry;
    }

    /** Analyst sets a grade. Validated; reasoned; timestamped. */
    public SourceRecord grade(String name, String reliability, String analyst, String reason) {
        SourceRecord rec = registry.findById(name)
                .orElseThrow(() -> new IllegalArgumentException("source not known"));
        String g = reliability == null ? null : reliability.trim().toUpperCase();
        if (g == null || !GRADES.contains(g)) {
            throw new IllegalArgumentException("reliability must be one of A,B,C,D,E,F");
        }
        if (analyst == null || analyst.isBlank()) {
            throw new IllegalArgumentException("analyst required");
        }
        if (reason == null || reason.trim().length() < 10) {
            throw new IllegalArgumentException("reason of at least 10 chars required");
        }
        rec.setReliability(g);
        rec.setReliabilitySetBy(analyst.trim());
        rec.setReliabilitySetAt(new Timestamp(System.currentTimeMillis()));
        rec.setReliabilityReason(reason.trim());
        return registry.save(rec);
    }

    /** Grade → ceiling cap. Pure. */
    public static String capForGrade(String grade) {
        if ("A".equals(grade) || "B".equals(grade)) return "HIGH";
        if ("C".equals(grade)) return "MODERATE";
        return "LOW";
    }

    /** Ceiling for one publisher in one case. Pure over grade + track record. */
    public static Ceiling ceiling(String publisher, String grade, TrackRecord track) {
        List<String> reasons = new ArrayList<>();
        String cap = capForGrade(grade);
        reasons.add("source grade " + (grade == null ? "ungraded" : grade)
                + " caps confidence at " + cap + "-capable");
        if (track.contradicted() > track.corroborated()) {
            cap = "LOW";
            reasons.add("track record in this case: contradicted " + track.contradicted()
                    + " > corroborated " + track.corroborated() + " — capped at LOW-capable");
        } else if (track.corroborated() > 0) {
            reasons.add("track record in this case: corroborated " + track.corroborated()
                    + ", contradicted " + track.contradicted());
        } else {
            reasons.add("no corroboration history in this case (used " + track.used() + "×)");
        }
        return new Ceiling(cap, reasons);
    }

    @SuppressWarnings("unchecked")
    public Map<String, TrackRecord> trackRecords(UUID iid) {
        Map<String, TrackRecord> out = new LinkedHashMap<>();
        List<Object[]> used = entityManager.createNativeQuery(
                "SELECT publisher, COUNT(*) FROM evidence WHERE investigation_id = :iid "
                + "AND synthetic = FALSE AND publisher IS NOT NULL GROUP BY publisher")
                .setParameter("iid", iid).getResultList();
        Map<String, Integer> usedMap = new LinkedHashMap<>();
        for (Object[] r : used) usedMap.put(String.valueOf(r[0]), ((Number) r[1]).intValue());
        // supporting publishers per hypothesis (this case only)
        List<Object[]> corr = entityManager.createNativeQuery(
                "SELECT DISTINCT e.publisher, he.hypothesis_id FROM hypothesis_evidence he "
                + "JOIN evidence e ON e.id = he.evidence_id "
                + "WHERE he.stance = 'SUPPORTS' AND e.synthetic = FALSE AND e.publisher IS NOT NULL "
                + "AND he.hypothesis_id IN (SELECT id FROM hypothesis WHERE investigation_id = :iid)")
                .setParameter("iid", iid).getResultList();
        // contradicted: publisher on the CONTRADICTS side of a conflicted hypothesis (this case only)
        List<Object> contra = entityManager.createNativeQuery(
                "SELECT DISTINCT e.publisher FROM hypothesis_evidence he "
                + "JOIN evidence e ON e.id = he.evidence_id "
                + "WHERE he.stance = 'CONTRADICTS' AND e.synthetic = FALSE AND e.publisher IS NOT NULL "
                + "AND he.hypothesis_id IN (SELECT hypothesis_id FROM v_hypothesis_conflicts "
                + "WHERE hypothesis_id IN (SELECT id FROM hypothesis WHERE investigation_id = :iid))")
                .setParameter("iid", iid).getResultList();
        Map<String, Integer> contraCount = new LinkedHashMap<>();
        for (Object row : contra) {
            // single-column native queries return scalars, not Object[]
            Object val = row instanceof Object[] arr ? arr[0] : row;
            String p = String.valueOf(val);
            contraCount.put(p, contraCount.getOrDefault(p, 0) + 1);
        }
        // hypothesis counts per publisher for corroboration: publisher counts as
        // corroborated when it supports a hypothesis that has ≥2 distinct supporting publishers
        Map<UUID, Set<String>> hypPubs = new LinkedHashMap<>();
        for (Object[] r : corr) {
            hypPubs.computeIfAbsent((UUID) r[1], k -> new java.util.HashSet<>()).add(String.valueOf(r[0]));
        }
        Map<String, Integer> corroborated = new LinkedHashMap<>();
        for (Map.Entry<UUID, Set<String>> en : hypPubs.entrySet()) {
            if (en.getValue().size() >= 2) {
                for (String p : en.getValue()) corroborated.put(p, corroborated.getOrDefault(p, 0) + 1);
            }
        }
        Set<String> pubs = new java.util.HashSet<>(usedMap.keySet());
        pubs.addAll(corroborated.keySet());
        pubs.addAll(contraCount.keySet());
        for (String p : pubs) {
            out.put(p, new TrackRecord(usedMap.getOrDefault(p, 0),
                    corroborated.getOrDefault(p, 0), contraCount.getOrDefault(p, 0)));
        }
        return out;
    }

    /** Case reliability ledger: per-publisher grade + track + ceiling. */
    public Map<String, Object> ledger(UUID iid) {
        Map<String, TrackRecord> tracks = trackRecords(iid);
        Map<String, SourceRecord> grades = new LinkedHashMap<>();
        for (SourceRecord r : registry.findAll()) grades.put(r.getName(), r);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, TrackRecord> en : tracks.entrySet()) {
            String pub = en.getKey();
            SourceRecord rec = grades.get(pub);
            String grade = rec == null ? null : rec.getReliability();
            Ceiling c = ceiling(pub, grade, en.getValue());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("publisher", pub);
            m.put("grade", grade);
            m.put("gradeReason", rec == null ? null : rec.getReliabilityReason());
            m.put("used", en.getValue().used());
            m.put("corroborated", en.getValue().corroborated());
            m.put("contradicted", en.getValue().contradicted());
            m.put("ceiling", c.ceiling());
            m.put("reasons", c.reasons());
            rows.add(m);
        }
        rows.sort((a, b) -> String.valueOf(a.get("publisher")).compareTo(String.valueOf(b.get("publisher"))));
        // case rollup: the weakest ceiling among contributing publishers
        List<String> order = List.of("HIGH", "MODERATE", "LOW");
        String rollup = "LOW";
        boolean any = false;
        int worst = -1;
        for (Map<String, Object> r : rows) {
            int idx = order.indexOf(String.valueOf(r.get("ceiling")));
            if (!any || idx > worst) {
                worst = idx;
                any = true;
            }
        }
        if (any) rollup = order.get(worst);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("publishers", rows);        out.put("caseCeiling", rows.isEmpty() ? "LOW" : rollup);
        out.put("note", "ceilings cap confidence vocabulary (HIGH/MODERATE/LOW capable); "
                + "they are not probabilities. Grades are analyst-set; tracks are computed live per case.");
        return out;
    }
}
