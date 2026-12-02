package com.military.intelligence.service;

import com.military.intelligence.domain.RelevanceVerdict;
import com.military.intelligence.repository.RelevanceVerdictRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.*;

/**
 * Calibration layer (F3). Scores map to display bands; calibrated intervals
 * appear ONLY from a fitted model row. Until then every lookup says
 * calibrated:false — a raw cosine is never presented as a probability.
 * ece() is computed purely from stored verdicts (overall + per-band gaps).
 */
@Service
public class CalibrationService {

    public static final String VERSION = "calib/1";

    private final RelevanceVerdictRepository verdicts;

    public CalibrationService(RelevanceVerdictRepository verdicts) {
        this.verdicts = verdicts;
    }

    public RelevanceVerdict record(String queryFingerprint, String resultFilename,
                                   double score, boolean relevant, String analyst) {
        if (queryFingerprint == null || queryFingerprint.isBlank()
                || queryFingerprint.length() > 64) {
            throw new IllegalArgumentException("queryFingerprint required (max 64)");
        }
        if (resultFilename == null || resultFilename.isBlank() || resultFilename.length() > 255) {
            throw new IllegalArgumentException("resultFilename required (max 255)");
        }
        if (!Double.isFinite(score) || score < 0.0 || score > 1.0) {
            throw new IllegalArgumentException("score must be within [0,1]");
        }
        RelevanceVerdict v = new RelevanceVerdict();
        v.setId(UUID.randomUUID());
        v.setQueryFingerprint(queryFingerprint);
        v.setResultFilename(resultFilename);
        v.setScoreAtVerdict((float) score);
        v.setRelevant(relevant);
        v.setAnalyst(analyst);
        v.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        return verdicts.save(v);
    }

    public static String band(double score) {
        if (score >= 0.8) return "HIGH";
        if (score >= 0.6) return "MEDIUM";
        return "LOW";
    }

    public Map<String, Object> reliability(double score) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("score", score);
        m.put("band", band(score));
        m.put("calibrated", false);
        m.put("interval", null);
        m.put("version", VERSION);
        m.put("note", "uncalibrated display band; intervals land with a fitted model");
        return m;
    }

    /** Overall accuracy + per-band accuracy/gap vs band midpoint proxy. */
    public Map<String, Object> ece() {
        List<RelevanceVerdict> all = verdicts.findAll();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("n", all.size());
        out.put("version", VERSION);
        if (all.isEmpty()) {
            out.put("accuracy", null);
            out.put("bands", List.of());
            out.put("note", "no verdicts yet — nothing to calibrate against");
            return out;
        }
        long hits = all.stream().filter(v -> Boolean.TRUE.equals(v.getRelevant())).count();
        out.put("accuracy", round((double) hits / all.size()));
        Map<String, List<RelevanceVerdict>> byBand = new LinkedHashMap<>();
        for (RelevanceVerdict v : all) {
            byBand.computeIfAbsent(band(v.getScoreAtVerdict()), k -> new ArrayList<>()).add(v);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var e : byBand.entrySet()) {
            long h = e.getValue().stream().filter(v -> Boolean.TRUE.equals(v.getRelevant())).count();
            double meanScore = e.getValue().stream().mapToDouble(RelevanceVerdict::getScoreAtVerdict).average().orElse(0);
            double acc = (double) h / e.getValue().size();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("band", e.getKey());
            r.put("n", e.getValue().size());
            r.put("accuracy", round(acc));
            r.put("meanScore", round(meanScore));
            r.put("gap", round(Math.abs(acc - meanScore)));
            rows.add(r);
        }
        out.put("bands", rows);
        return out;
    }

    private static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
