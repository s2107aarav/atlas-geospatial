package com.military.intelligence.controller;

import com.military.intelligence.repository.TacticalTerrainRepository;
import com.military.intelligence.service.RemoteClipService;
import com.military.intelligence.service.RemoteClipUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * natural-language → imagery retrieval over real GeoRSCLIP vectors.
 * Text is embedded by the pinned worker model; cosine runs only against rows
 * carrying the same model revision. Missing weights → 503 unavailable.
 * Results are retrieval candidates with full provenance, not findings.
 */
@RestController
@RequestMapping("/api/v1/intelligence/text-search")
public class TextSearchController {

    private static final Logger log = LoggerFactory.getLogger(TextSearchController.class);

    private final RemoteClipService clip;
    private final TacticalTerrainRepository terrain;

    public TextSearchController(RemoteClipService clip, TacticalTerrainRepository terrain) {
        this.clip = clip;
        this.terrain = terrain;
    }

    @PostMapping
    public ResponseEntity<?> search(@RequestBody Map<String, Object> body) {
        try {
            String text = body.get("text") == null ? null : String.valueOf(body.get("text"));
            int topK = body.get("topK") == null ? 5 : Integer.parseInt(String.valueOf(body.get("topK")));
            double threshold = body.get("threshold") == null ? 0.0 : Double.parseDouble(String.valueOf(body.get("threshold")));
            String terrainClass = body.get("terrainClass") == null ? null : String.valueOf(body.get("terrainClass"));
            if (text == null || text.isBlank() || text.length() > 512) {
                return ResponseEntity.badRequest().body(Map.of("error", "text query 1..512 chars required"));
            }
            if (topK < 1 || topK > 20) {
                return ResponseEntity.badRequest().body(Map.of("error", "topK must be 1..20"));
            }
            if (Double.isNaN(threshold) || threshold < 0.0 || threshold > 1.0) {
                return ResponseEntity.badRequest().body(Map.of("error", "threshold must be 0..1"));
            }
            RemoteClipService.ClipVector q = clip.embedText(text.strip());
            List<Object[]> rows = terrain.findTextNeighborsNative(
                    RemoteClipService.toVectorLiteral(q.vector()), topK, threshold,
                    (terrainClass == null || terrainClass.isBlank()) ? null : terrainClass,
                    RemoteClipService.REVISION);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object[] r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("filename", r[0]);
                m.put("latitude", r[1]);
                m.put("longitude", r[2]);
                m.put("terrainClass", r[3]);
                m.put("ndvi", r[4]);
                m.put("ndwi", r[5]);
                m.put("brightness", r[6]);
                m.put("score", r[7]);
                m.put("model", r[8]);
                m.put("revision", r[9]);
                out.add(m);
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("results", out);
            resp.put("model", Map.of("model", q.model(), "revision", q.revision(),
                    "dim", RemoteClipService.DIM));
            resp.put("realEmbedding", true);
            return ResponseEntity.ok(resp);
        } catch (RemoteClipUnavailableException ex) {
            return ResponseEntity.status(503).body(Map.of("error", ex.getMessage(), "unavailable", true));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(502).body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("text search failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "text search unavailable"));
        }
    }
}
