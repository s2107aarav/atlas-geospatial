package com.military.intelligence.service;

import com.military.intelligence.domain.CollectionGap;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.CollectionGapRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Next-best-observation: deterministic collection prioritization.
 * Combines ACH diagnosticity (what would discriminate), contested hypotheses
 * (what needs adjudication), open gaps (what analysts already asked for),
 * untested hypotheses, and UNVERIFIED backlog. Heuristic priority scores,
 * never probabilities. Versioned method for audit.
 */
@Service
public class NextBestObservationService {

    public static final String METHOD_VERSION = "nbo/1";

    private final HypothesisRepository hypotheses;
    private final EvidenceRepository evidence;
    private final CollectionGapRepository gaps;
    private final AchService ach;

    public NextBestObservationService(HypothesisRepository hypotheses, EvidenceRepository evidence,
                                      CollectionGapRepository gaps, AchService ach) {
        this.hypotheses = hypotheses;
        this.evidence = evidence;
        this.gaps = gaps;
        this.ach = ach;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> rank(UUID investigationId) {
        List<Hypothesis> hyps = hypotheses.findByInvestigationId(investigationId);
        List<Evidence> evs = evidence.findByInvestigationId(investigationId);
        List<CollectionGap> openGaps = gaps.findByInvestigationId(investigationId).stream()
                .filter(g -> "OPEN".equals(g.getStatus())).toList();

        Map<String, Object> matrix;
        try {
            matrix = ach.matrix(investigationId);
        } catch (Exception e) {
            matrix = Map.of("diagnosticity", List.of(), "inconsistent", Map.of(), "grid", Map.of());
        }

        List<Map<String, Object>> proposals = new ArrayList<>();

        // 1. Discriminators: top split evidence.
        List<Map<String, Object>> diag = (List<Map<String, Object>>)
                matrix.getOrDefault("diagnosticity", List.of());
        for (int i = 0; i < Math.min(3, diag.size()); i++) {
            var d = diag.get(i);
            double gain = d.get("diagnosticity") instanceof Number n ? n.doubleValue() : 0.0;
            if (gain <= 0.0) break;
            proposals.add(prop("DISCRIMINATE",
                    "Re-examine " + shortId(d.get("evidenceId")) + " (Δ=" + String.format("%.2f", gain) + ")",
                    "Rated both consistent and inconsistent across hypotheses (" + d.get("ratings")
                            + "). One focused review of this row discriminates most.",
                    d.get("evidenceId"), null, null, gain, "LOW",
                    "ANALYST_REVIEW of stored row; no new collection"));
        }

        // 2. Contested hypotheses (both C- and I-family ACH ratings).
        Map<UUID, Boolean> inconsistent = (Map<UUID, Boolean>)
                matrix.getOrDefault("inconsistent", Map.of());
        for (Hypothesis h : hyps) {
            if (Boolean.TRUE.equals(inconsistent.get(h.getId()))) {
                proposals.add(prop("ADJUDICATE",
                        "Adjudicate: " + truncate(h.getStatement(), 80),
                        "ACH shows both consistent and inconsistent ratings. Analyst decides; system never auto-resolves.",
                        null, List.of(h.getId()), null, 0.6, "LOW",
                        "ANALYST adjudication with journaled rationale"));
            }
        }

        // 3. Open gaps (analyst-authored unknowns first).
        for (int i = 0; i < Math.min(3, openGaps.size()); i++) {
            CollectionGap g = openGaps.get(i);
            proposals.add(prop("FILL_GAP",
                    "Collect: " + truncate(g.getDescription(), 90),
                    "Open gap" + (g.getNeededType() != null ? " needing " + g.getNeededType() : "")
                            + (g.getNeededTimeframe() != null ? " (" + g.getNeededTimeframe() + ")" : "")
                            + ". Lawful sources only.",
                    null, null, g.getId(), 0.5 - i * 0.05, "MEDIUM",
                    g.getNeededType() != null ? g.getNeededType() : "see gap detail"));
        }

        // 4. Untested hypotheses (no ACH row).
        Map<UUID, Map<UUID, String>> grid = (Map<UUID, Map<UUID, String>>)
                matrix.getOrDefault("grid", Map.of());
        for (Hypothesis h : hyps) {
            Map<UUID, String> row = grid.get(h.getId());
            if ((row == null || row.isEmpty()) && !"AUTO_RED_TEAM".equals(h.getOrigin())) {
                proposals.add(prop("TEST",
                        "Test: " + truncate(h.getStatement(), 80),
                        "No ACH ratings yet. Rate existing evidence CC/C/N/I/II against it before collecting more.",
                        null, List.of(h.getId()), null, 0.4, "LOW",
                        "ACH_RATING of stored evidence"));
            }
        }

        // 5. UNVERIFIED backlog → promotion work.
        long unverified = evs.stream()
                .filter(e -> !"REAL".equals(e.getProvenanceClass())
                        && !"SYNTHETIC".equals(e.getProvenanceClass()))
                .count();
        if (unverified > 0) {
            proposals.add(prop("VERIFY",
                    "Promote " + unverified + " UNVERIFIED row(s) to REAL",
                    "Hash + transform chain present rows await human-signed promotion. Pack and links need REAL.",
                    null, null, null, 0.35, "LOW",
                    "EVIDENCE_PROMOTION with justification"));
        }

        if (evs.isEmpty()) {
            proposals.add(0, prop("BLIND",
                    "No evidence collected — collection is blind",
                    "Intake lawful documents/observations or pull GDELT/weather before hypothesizing.",
                    null, null, null, 1.0, "MEDIUM", "INTAKE"));
        }

        proposals.sort((a, b) -> Double.compare(
                ((Number) b.get("expectedGain")).doubleValue(),
                ((Number) a.get("expectedGain")).doubleValue()));
        for (int i = 0; i < proposals.size(); i++) {
            proposals.get(i).put("rank", i + 1);
        }

        return Map.of("methodVersion", METHOD_VERSION,
                "generatedAt", Instant.now().toString(),
                "gainNote", "heuristic priority 0..1, not a probability; deterministic for audit",
                "proposals", proposals);
    }

    private Map<String, Object> prop(String kind, String title, String rationale,
                                     Object evidenceId, List<UUID> hypothesisIds, UUID gapId,
                                     double gain, String cost, String lawfulSource) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("title", title);
        m.put("rationale", rationale);
        if (evidenceId != null) m.put("evidenceId", evidenceId);
        if (hypothesisIds != null) m.put("hypothesisIds", hypothesisIds);
        if (gapId != null) m.put("gapId", gapId);
        m.put("expectedGain", Math.round(gain * 1000.0) / 1000.0);
        m.put("cost", cost);
        m.put("lawfulSource", lawfulSource);
        return m;
    }

    private static String shortId(Object id) {
        String s = String.valueOf(id);
        return "EV-" + (s.length() > 8 ? s.substring(0, 8) : s);
    }

    private static String truncate(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }
}
