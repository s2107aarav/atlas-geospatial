package com.military.intelligence.controller;

import com.military.intelligence.service.DriftService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Measured drift registry: ranked windows and per-tile history. */
@RestController
@RequestMapping("/api/v1/intelligence/drift")
public class DriftController {

    private static final Logger log = LoggerFactory.getLogger(DriftController.class);

    private final DriftService drift;

    public DriftController(DriftService drift) {
        this.drift = drift;
    }

    @GetMapping("/top")
    public ResponseEntity<?> top(@RequestParam(value = "minDrift", defaultValue = "0.05") float minDrift,
                                 @RequestParam(value = "limit", defaultValue = "20") int limit) {
        try {
            return ResponseEntity.ok(Map.of("bandsVersion", DriftService.BANDS_VERSION,
                    "windows", drift.top(minDrift, limit)));
        } catch (Exception ex) {
            log.error("drift top failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Drift query failed"));
        }
    }

    @GetMapping("/tile")
    public ResponseEntity<?> tile(@RequestParam("key") String tileKey) {
        if (tileKey == null || tileKey.isBlank() || tileKey.length() > 256) {
            return ResponseEntity.badRequest().body(Map.of("error", "tile key required (max 256)"));
        }
        try {
            return ResponseEntity.ok(Map.of("tileKey", tileKey, "windows", drift.forTile(tileKey)));
        } catch (Exception ex) {
            log.error("drift tile failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Drift query failed"));
        }
    }
}
