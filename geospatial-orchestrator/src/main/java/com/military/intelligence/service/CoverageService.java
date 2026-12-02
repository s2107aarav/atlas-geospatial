package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Coverage lite (F4). No new tables: blindness is summarized live from stored
 * evidence, revisit windows from constellation revisit cycles — both labeled
 * ESTIMATED. Sensor-level blindness (per-cell cloud/S1 gaps) and TLE orbit
 * propagation are the documented upgrades; nothing here pretends to be them.
 */
@Service
public class CoverageService {

    public static final String METHOD = "coverage-lite/1";

    private final EvidenceRepository evidence;

    public CoverageService(EvidenceRepository evidence) {
        this.evidence = evidence;
    }

    public Map<String, Object> coverage(UUID investigationId, Double lat, Double lon) {
        List<Evidence> all = evidence.findByInvestigationId(investigationId);
        List<Evidence> real = all.stream()
                .filter(e -> "REAL".equals(e.getProvenanceClass())).toList();
        long rasters = real.stream()
                .filter(e -> e.getSourceType() != null && e.getSourceType().startsWith("SATELLITE"))
                .count();
        List<Long> times = real.stream().map(Evidence::getObservedAt).filter(Objects::nonNull)
                .map(Timestamp::getTime).sorted().toList();
        Map<String, Object> blindness = new LinkedHashMap<>();
        blindness.put("method", METHOD);
        blindness.put("realEvidence", real.size());
        blindness.put("realRasters", rasters);
        blindness.put("unverifiedShare", all.isEmpty() ? 0.0
                : round((double) (all.size() - real.size()) / all.size()));
        blindness.put("dateSpanDays", times.size() < 2 ? 0
                : (times.get(times.size() - 1) - times.get(0)) / 86_400_000L);
        blindness.put("grade", rasters == 0 ? "BLIND" : real.size() < 3 ? "THIN" : "COVERED");
        blindness.put("note", "Collection-level summary. Per-cell cloud/S1-gap blindness needs L2A scenes.");

        List<Map<String, Object>> windows = revisitWindows(lat, lon);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("method", METHOD);
        out.put("blindness", blindness);
        out.put("revisitWindows", windows);
        return out;
    }

    /** Candidate overpass windows from constellation cycles. Planning hints, not tasking. */
    static List<Map<String, Object>> revisitWindows(Double lat, Double lon) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (lat == null || lon == null || !Double.isFinite(lat) || !Double.isFinite(lon)
                || lat < -90 || lat > 90 || lon < -180 || lon > 180) {
            return out;
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        // Sentinel-2A/B combined ~5-day revisit; Landsat 8/9 combined ~8-day.
        int[][] constellations = {{5, 6}, {8, 4}};
        String[] names = {"Sentinel-2 (A/B combined, ~5d)", "Landsat 8/9 (combined, ~8d)"};
        for (int c = 0; c < constellations.length; c++) {
            int cycle = constellations[c][0];
            for (int i = 0; i < constellations[c][1]; i++) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("sensor", names[c]);
                w.put("date", today.plusDays((long) (i + 1) * cycle).toString());
                w.put("confidence", "LOW");
                w.put("method", "ESTIMATED-CYCLE");
                out.add(w);
            }
        }
        out.add(Map.of("note",
                "Cycle estimates only. TLE orbit propagation is the upgrade; cloud will still ruin passes."));
        return out;
    }

    private static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
