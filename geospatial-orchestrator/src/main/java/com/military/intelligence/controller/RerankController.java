package com.military.intelligence.controller;

import com.military.intelligence.domain.SearchResult;
import com.military.intelligence.service.RankerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Deterministic rerank of stored hits with named physics terms. No model calls. */
@RestController
@RequestMapping("/api/v1/intelligence/rerank")
public class RerankController {

    private static final Logger log = LoggerFactory.getLogger(RerankController.class);

    private final RankerService ranker;

    public RerankController(RankerService ranker) {
        this.ranker = ranker;
    }

    public record RerankRequest(List<SearchResult> results, Double ndvi, Double ndwi,
                                Double brightness, String version) {}

    @PostMapping
    public ResponseEntity<?> rerank(@RequestBody RerankRequest req) {
        if (req == null || req.results() == null || req.results().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "results required"));
        }
        if (req.results().size() > 200) {
            return ResponseEntity.badRequest().body(Map.of("error", "max 200 results"));
        }
        for (Double d : new Double[]{req.ndvi(), req.ndwi(), req.brightness()}) {
            if (d == null || !Double.isFinite(d)) {
                return ResponseEntity.badRequest().body(Map.of("error", "finite query ndvi/ndwi/brightness required"));
            }
        }
        try {
            var scored = ranker.rerank(req.results(), req.ndvi(), req.ndwi(), req.brightness(), req.version());
            var rows = scored.stream().map(s -> Map.of(
                    "filename", String.valueOf(s.result().getFilename()),
                    "score", s.score(),
                    "terms", s.terms())).collect(Collectors.toList());
            return ResponseEntity.ok(Map.of("version", req.version() == null ? "hybrid/1" : req.version(),
                    "ranked", rows));
        } catch (Exception ex) {
            log.error("rerank failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Rerank failed"));
        }
    }
}
