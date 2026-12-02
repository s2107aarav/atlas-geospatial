package com.military.intelligence.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.RankerVersion;
import com.military.intelligence.domain.SearchResult;
import com.military.intelligence.repository.RankerVersionRepository;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Physics-informed reranker (F2). Deterministic named penalty terms over the
 * stored spectral indices — every score carries its term values, citable in
 * review. Weights come from the ranker_version row (default hybrid/1 when the
 * table is empty, e.g. unit tests or pre-023 databases).
 *
 * Terms (hybrid/1):
 * - ndvi_range_veto: result ndvi outside [-1,1] is a data error → score 0.
 * - water_mismatch: water-like query (ndwi &gt; 0.2) vs dry result (ndwi &lt; 0)
 *   or inverse → −0.25.
 * - albedo_gap: |query − result| brightness / 10000 → −0.10 × gap.
 */
@Service
public class RankerService {

    public static final String DEFAULT_VERSION = "hybrid/1";

    private final RankerVersionRepository versions;
    private final ObjectMapper mapper = new ObjectMapper();

    public RankerService(RankerVersionRepository versions) {
        this.versions = versions;
    }

    public record Scored(SearchResult result, double score, Map<String, Double> terms) {}

    /** Rerank in-memory hits against query indices. Pure apart from weight lookup. */
    public List<Scored> rerank(List<SearchResult> hits, double qNdvi, double qNdwi,
                               double qBrightness, String version) {
        double[] w = weights(version);
        List<Scored> out = new ArrayList<>();
        for (SearchResult r : hits) {
            Map<String, Double> terms = new LinkedHashMap<>();
            double base = w[0] * r.getVitScore() + w[1] * r.getNdviScore()
                    + w[2] * r.getNdwiScore() + w[3] * r.getBrightnessScore();
            terms.put("base", round(base));
            if (r.getNdvi() < -1.0f || r.getNdvi() > 1.0f) {
                terms.put("ndvi_range_veto", -base);
                out.add(new Scored(r, 0.0, terms));
                continue;
            }
            double penalty = 0.0;
            boolean qWater = qNdwi > 0.2;
            boolean rWater = r.getNdwi() > 0.2;
            boolean rDry = r.getNdwi() < 0.0;
            double mismatch = (qWater && rDry) || (!qWater && rWater && qNdwi < -0.1) ? 0.25 : 0.0;
            terms.put("water_mismatch", -mismatch);
            penalty += mismatch;
            double gap = Math.abs(qBrightness - r.getBrightness()) / 10000.0;
            double albedo = Math.min(0.10 * gap, 0.10);
            terms.put("albedo_gap", -round(albedo));
            penalty += albedo;
            out.add(new Scored(r, round(Math.max(base - penalty, 0.0)), terms));
        }
        out.sort((a, b) -> Double.compare(b.score(), a.score()));
        return out;
    }

    double[] weights(String version) {
        double[] fallback = {0.70, 0.15, 0.10, 0.05};
        try {
            Optional<RankerVersion> row = versions.findById(version == null ? DEFAULT_VERSION : version);
            if (row.isEmpty() || row.get().getWeights() == null) return fallback;
            JsonNode n = mapper.readTree(row.get().getWeights());
            return new double[]{n.path("prithvi").asDouble(0.70), n.path("ndvi").asDouble(0.15),
                    n.path("ndwi").asDouble(0.10), n.path("albedo").asDouble(0.05)};
        } catch (Exception e) {
            return fallback;
        }
    }

    private static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
