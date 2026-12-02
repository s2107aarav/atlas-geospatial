package com.military.intelligence.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

/** Phase 4: fusion stub — per-source confidence, no auto-nomination. FIRMS/AIS live in 4.1. */
@RestController
@RequestMapping("/api/v1/intelligence/fusion")
public class FusionController {

    @GetMapping
    public ResponseEntity<?> fuse(@RequestParam("lat") double lat,
                                  @RequestParam("lon") double lon) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon) || lat < -90 || lat > 90 || lon < -180 || lon > 180)
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid lat/lon"));
        // Honest stub: no live FIRMS/AIS keys in demo, so sources report unavailable with confidence 0.
        // Analyst must confirm; convergence never auto-nominates.
        var sources = List.of(
                Map.of("source", "SAR-intensity", "status", "stub", "confidence", 0.0,
                        "note", "intensity-change heuristic only (not coherence — coherence needs SLC phase pairs); needs Sentinel-1 pair, use sar_branch locally"),
                Map.of("source", "FIRMS-VIIRS", "status", "stub", "confidence", 0.0,
                        "note", "needs NASA FIRMS API key; configure in Phase 4.1"),
                Map.of("source", "AIS-gap", "status", "unavailable", "confidence", 0.0,
                        "note", "AIS unavailable: free feeds prohibit redistribution; density-via-GFW scoped, not wired")
        );
        return ResponseEntity.ok(Map.of(
                "lat", lat, "lon", lon,
                "verdict", "INSUFFICIENT — no live sources configured",
                "sources", sources,
                "policy", "human-in-loop mandatory; stub never confirms"));
    }
}
