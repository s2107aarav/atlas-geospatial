package com.military.intelligence.service;

import com.military.intelligence.domain.AchCell;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.AchCellRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.*;

/**
 * ACH matrix as data: ratings per hypothesis×evidence, diagnosticity per
 * evidence (split across hypotheses scores high), inconsistency per hypothesis.
 * Deterministic — no LLM. Ratings: CC/C/N/I/II.
 */
@Service
public class AchService {

    public static final Set<String> RATINGS = Set.of("CC", "C", "N", "I", "II");

    private final AchCellRepository cells;
    private final HypothesisRepository hypotheses;
    private final EvidenceRepository evidence;

    public AchService(AchCellRepository cells, HypothesisRepository hypotheses,
                      EvidenceRepository evidence) {
        this.cells = cells;
        this.hypotheses = hypotheses;
        this.evidence = evidence;
    }

    @Transactional
    public AchCell rate(UUID hypothesisId, UUID evidenceId, String rating,
                        String rationale, String analyst) {
        String r = rating == null ? "N" : rating.trim().toUpperCase();
        if (!RATINGS.contains(r)) {
            throw new IllegalArgumentException("rating must be one of " + RATINGS);
        }
        Hypothesis h = hypotheses.findById(hypothesisId)
                .orElseThrow(() -> new IllegalArgumentException("hypothesis not found"));
        var e = evidence.findById(evidenceId)
                .orElseThrow(() -> new IllegalArgumentException("evidence not found"));
        if (!java.util.Objects.equals(h.getInvestigationId(), e.getInvestigationId())) {
            throw new IllegalArgumentException("evidence belongs to another investigation");
        }
        var verdict = new EvidenceQuarantineService(evidence).canAttach(e);
        if (!verdict.allowed()) throw new IllegalStateException("quarantined: " + verdict.reason());
        AchCell c = new AchCell();
        c.setHypothesisId(hypothesisId);
        c.setEvidenceId(evidenceId);
        c.setRating(r);
        c.setRationale(rationale);
        c.setAnalyst(analyst);
        c.setRatedAt(new Timestamp(System.currentTimeMillis()));
        return cells.save(c);
    }

    /** Matrix + diagnosticity ranking for one investigation. */
    public Map<String, Object> matrix(UUID investigationId) {
        List<Hypothesis> hyps = hypotheses.findByInvestigationId(investigationId);
        Map<UUID, Map<UUID, String>> grid = new HashMap<>();
        Map<UUID, List<String>> byEvidence = new HashMap<>();

        for (Hypothesis h : hyps) {
            Map<UUID, String> row = new HashMap<>();
            for (AchCell c : cells.findByHypothesisId(h.getId())) {
                row.put(c.getEvidenceId(), c.getRating());
                byEvidence.computeIfAbsent(c.getEvidenceId(), k -> new ArrayList<>()).add(c.getRating());
            }
            grid.put(h.getId(), row);
        }

        // Diagnosticity: 1 - max_share. All-agree => 0, evenly split => high.
        List<Map<String, Object>> ranked = new ArrayList<>();
        for (var e : byEvidence.entrySet()) {
            List<String> rs = e.getValue();
            Map<String, Integer> counts = new HashMap<>();
            for (String r : rs) counts.merge(family(r), 1, Integer::sum);
            int max = counts.values().stream().mapToInt(i -> i).max().orElse(1);
            double diagnosticity = rs.size() <= 1 ? 0.0 : 1.0 - (double) max / rs.size();
            ranked.add(Map.of("evidenceId", e.getKey(), "ratings", rs,
                    "diagnosticity", Math.round(diagnosticity * 1000.0) / 1000.0));
        }
        ranked.sort((a, b) -> Double.compare((Double) b.get("diagnosticity"), (Double) a.get("diagnosticity")));

        // Inconsistency per hypothesis: has both C-family and I-family ratings.
        Map<UUID, Boolean> inconsistent = new HashMap<>();
        for (Hypothesis h : hyps) {
            Set<String> fams = new HashSet<>();
            for (AchCell c : cells.findByHypothesisId(h.getId())) fams.add(family(c.getRating()));
            inconsistent.put(h.getId(), fams.contains("C") && fams.contains("I"));
        }

        return Map.of("hypotheses", hyps.stream().map(Hypothesis::getId).toList(),
                "grid", grid, "diagnosticity", ranked, "inconsistent", inconsistent);
    }

    static String family(String rating) {
        return switch (rating) {
            case "CC", "C" -> "C";
            case "II", "I" -> "I";
            default -> "N";
        };
    }
}
