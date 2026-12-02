package com.military.intelligence.service;

import com.military.intelligence.domain.SceneSeries;
import com.military.intelligence.repository.SceneSeriesRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Measured change registry reads. Drift rows come from series_ingest.py
 * (real temporal stack embeddings); this service only ranks and labels them.
 * Bands: STABLE &lt; 0.05, SHIFT 0.05–0.2, REWORK &gt; 0.2. Thresholds are
 * versioned here (drift-bands/1) so assessments cite the exact cutoffs.
 */
@Service
public class DriftService {

    public static final String BANDS_VERSION = "drift-bands/1";

    private final SceneSeriesRepository series;

    public DriftService(SceneSeriesRepository series) {
        this.series = series;
    }

    public static String band(double drift) {
        if (!Double.isFinite(drift) || drift < 0) return "UNKNOWN";
        if (drift < 0.05) return "STABLE";
        if (drift <= 0.2) return "SHIFT";
        return "REWORK";
    }

    public List<Map<String, Object>> top(float minDrift, int limit) {
        int n = Math.min(Math.max(limit, 1), 100);
        float floor = Math.max(minDrift, 0.0f);
        return series.findByDriftGreaterThanEqualOrderByDriftDesc(floor).stream()
                .limit(n).map(this::row).collect(Collectors.toList());
    }

    public List<Map<String, Object>> forTile(String tileKey) {
        return series.findByTileKeyOrderByT2Desc(tileKey).stream()
                .limit(50).map(this::row).collect(Collectors.toList());
    }

    private Map<String, Object> row(SceneSeries s) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("id", String.valueOf(s.getId()));
        m.put("tileKey", String.valueOf(s.getTileKey()));
        m.put("t0", String.valueOf(s.getT0()));
        m.put("t1", s.getT1() == null ? null : String.valueOf(s.getT1()));
        m.put("t2", String.valueOf(s.getT2()));
        m.put("drift", s.getDrift() == null ? 0.0f : s.getDrift());
        m.put("band", band(s.getDrift() == null ? -1 : s.getDrift()));
        m.put("bandsVersion", BANDS_VERSION);
        m.put("modelRevision", String.valueOf(s.getModelRevision()));
        return m;
    }
}
