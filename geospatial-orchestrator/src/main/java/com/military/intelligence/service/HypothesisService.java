package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Hypotheses are analyst-owned: status is set by analysts, never derived by the
 * system — even when evidence sits on both sides. This service surfaces sides,
 * diversity, and time span so the analyst can judge; it concludes nothing.
 */
@Service
public class HypothesisService {

    public static final Set<String> STATUSES =
            Set.of("OPEN", "SUPPORTED", "CONTRADICTED", "INSUFFICIENT_EVIDENCE");
    public static final Set<String> STANCES = Set.of("SUPPORTS", "CONTRADICTS", "NEUTRAL");
    public static final Set<String> LINK_STRENGTHS = Set.of("STRONG", "MODERATE", "WEAK");

    private final HypothesisRepository hypotheses;
    private final EvidenceRepository evidence;
    private final EvidenceQuarantineService quarantine;
    private final CircularityService circularity;

    @PersistenceContext
    private EntityManager entityManager;

    public HypothesisService(HypothesisRepository hypotheses, EvidenceRepository evidence,
                             EvidenceQuarantineService quarantine) {
        this(hypotheses, evidence, quarantine, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public HypothesisService(HypothesisRepository hypotheses, EvidenceRepository evidence,
                             EvidenceQuarantineService quarantine, CircularityService circularity) {
        this.hypotheses = hypotheses;
        this.evidence = evidence;
        this.quarantine = quarantine;
        this.circularity = circularity;
    }

    public Hypothesis create(UUID investigationId, String statement, String status, String analyst) {
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("Hypothesis statement is required");
        }
        String st = status != null ? status : "OPEN";
        if (!STATUSES.contains(st)) {
            throw new IllegalArgumentException("Invalid hypothesis status: " + status);
        }
        Hypothesis h = new Hypothesis();
        h.setId(UUID.randomUUID());
        h.setInvestigationId(investigationId);
        h.setStatement(statement.trim());
        h.setStatus(st);
        h.setAnalyst(analyst);
        h.setOrigin("ANALYST");
        h.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        return hypotheses.save(h);
    }

    /** Devil's advocate: same evidence, counter-reading. Stays OPEN forever — can never conclude. */
    public Hypothesis createRedTeam(UUID investigationId, String statement, String analyst) {
        Hypothesis h = create(investigationId, statement, "OPEN", analyst);
        h.setOrigin("AUTO_RED_TEAM");
        return hypotheses.save(h);
    }

    @Transactional
    public void linkEvidence(UUID hypothesisId, UUID evidenceId, String stance, String note, String analyst) {
        linkEvidence(hypothesisId, evidenceId, stance, note, analyst, "MODERATE");
    }

    @Transactional
    public void linkEvidence(UUID hypothesisId, UUID evidenceId, String stance,
                             String note, String analyst, String strength) {
        Hypothesis h = hypotheses.findById(hypothesisId)
                .orElseThrow(() -> new IllegalArgumentException("hypothesis not found"));
        if (stance == null || !STANCES.contains(stance)) {
            throw new IllegalArgumentException("stance must be one of " + STANCES);
        }
        String st = (strength == null || strength.isBlank()) ? "MODERATE" : strength.toUpperCase();
        if (!LINK_STRENGTHS.contains(st)) {
            throw new IllegalArgumentException("strength must be one of " + LINK_STRENGTHS);
        }
        Evidence linked = evidence.findById(evidenceId)
                .orElseThrow(() -> new IllegalStateException("quarantined: evidence not found"));
        if (!java.util.Objects.equals(h.getInvestigationId(), linked.getInvestigationId())) {
            throw new IllegalArgumentException("evidence belongs to another investigation");
        }
        // Quarantine enforced at the only write path into hypothesis evidence.
        var verdict = quarantine.canAttachToAssessment(evidenceId);
        if (!verdict.allowed()) {
            throw new IllegalStateException("quarantined: " + verdict.reason());
        }
        entityManager.createNativeQuery(
                "INSERT INTO hypothesis_evidence(hypothesis_id, evidence_id, stance, note, analyst, strength) "
                + "VALUES (:hid, :vid, :stance, :note, :analyst, :strength) "
                + "ON CONFLICT (hypothesis_id, evidence_id) DO UPDATE SET stance = EXCLUDED.stance, "
                + "note = EXCLUDED.note, analyst = EXCLUDED.analyst, strength = EXCLUDED.strength")
                .setParameter("hid", h.getId())
                .setParameter("vid", evidenceId)
                .setParameter("stance", stance)
                .setParameter("note", note)
                .setParameter("analyst", analyst)
                .setParameter("strength", st)
                .executeUpdate();
    }

    @Transactional
    public Hypothesis setStatus(UUID hypothesisId, String status, String analyst) {
        Hypothesis h = hypotheses.findById(hypothesisId)
                .orElseThrow(() -> new IllegalArgumentException("hypothesis not found"));
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("Invalid hypothesis status: " + status);
        }
        if ("AUTO_RED_TEAM".equals(h.getOrigin()) && !"OPEN".equals(status)) {
            throw new IllegalArgumentException("red-team hypotheses stay OPEN (training only)");
        }
        h.setStatus(status);
        h.setAnalyst(analyst);
        return hypotheses.save(h);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> detail(UUID hypothesisId) {
        Hypothesis h = hypotheses.findById(hypothesisId)
                .orElseThrow(() -> new IllegalArgumentException("hypothesis not found"));
        List<Object[]> rows = entityManager.createNativeQuery(
                "SELECT e.id, e.source_type, e.publisher, e.strength, e.observed_at, he.stance, he.note, he.strength "
                + "FROM hypothesis_evidence he JOIN evidence e ON e.id = he.evidence_id "
                + "WHERE he.hypothesis_id = :hid ORDER BY he.created_at")
                .setParameter("hid", hypothesisId)
                .getResultList();
        List<Map<String, Object>> supports = new ArrayList<>();
        List<Map<String, Object>> contradicts = new ArrayList<>();
        List<Map<String, Object>> neutral = new ArrayList<>();
        Set<String> publishers = new HashSet<>();
        Set<String> strengths = new HashSet<>();
        Timestamp minT = null, maxT = null;
        for (Object[] r : rows) {
            Map<String, Object> item = new HashMap<>();
            item.put("evidenceId", r[0]);
            item.put("sourceType", r[1]);
            item.put("publisher", r[2]);
            item.put("strength", r[3]);
            item.put("observedAt", r[4]);
            item.put("stance", r[5]);
            item.put("note", r[6]);
            item.put("linkStrength", r.length > 7 ? r[7] : null);
            if (r[2] != null) publishers.add(String.valueOf(r[2]));
            if (r[3] != null) strengths.add(String.valueOf(r[3]));
            if (r[4] instanceof Timestamp t) {
                if (minT == null || t.before(minT)) minT = t;
                if (maxT == null || t.after(maxT)) maxT = t;
            }
            switch (String.valueOf(r[5])) {
                case "SUPPORTS" -> supports.add(item);
                case "CONTRADICTS" -> contradicts.add(item);
                default -> neutral.add(item);
            }
        }
        Map<String, Object> out = new HashMap<>();
        out.put("id", h.getId());
        out.put("statement", h.getStatement());
        out.put("status", h.getStatus());
        out.put("supports", supports);
        out.put("contradicts", contradicts);
        out.put("neutral", neutral);
        out.put("contradictionDetected", !supports.isEmpty() && !contradicts.isEmpty());
        out.put("independentPublishers", publishers.size());
        out.put("strengthsPresent", strengths);
        out.put("evidenceTimeSpan", minT != null ? Map.of("from", minT, "to", maxT) : null);
        if (circularity != null) {
            try {
                out.put("origins", circularity.originsForHypothesis(hypothesisId, h.getInvestigationId()));
            } catch (Exception e) {
                out.put("origins", Map.of("error", "origin computation unavailable"));
            }
        }
        return out;
    }

    public List<Hypothesis> list(UUID investigationId) {
        return hypotheses.findByInvestigationId(investigationId);
    }

    public UUID investigationOf(UUID hypothesisId) {
        return hypotheses.findById(hypothesisId).map(Hypothesis::getInvestigationId).orElse(null);
    }
}
