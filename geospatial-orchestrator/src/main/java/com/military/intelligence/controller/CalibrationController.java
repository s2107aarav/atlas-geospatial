package com.military.intelligence.controller;

import com.military.intelligence.service.CalibrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Relevance verdicts in, honesty out: bands, calibration state, ECE-from-data. */
@RestController
@RequestMapping("/api/v1/intelligence/calibration")
public class CalibrationController {

    private static final Logger log = LoggerFactory.getLogger(CalibrationController.class);

    private final CalibrationService calibration;

    public CalibrationController(CalibrationService calibration) {
        this.calibration = calibration;
    }

    @PostMapping("/verdicts")
    public ResponseEntity<?> verdict(@RequestBody Map<String, Object> body) {
        try {
            Object score = body.get("score");
            Object relevant = body.get("relevant");
            if (score == null || relevant == null) {
                return ResponseEntity.badRequest().body(Map.of("error", "score + relevant required"));
            }
            var v = calibration.record(
                    body.get("queryFingerprint") == null ? null : String.valueOf(body.get("queryFingerprint")),
                    body.get("resultFilename") == null ? null : String.valueOf(body.get("resultFilename")),
                    ((Number) score).doubleValue(),
                    Boolean.parseBoolean(String.valueOf(relevant)),
                    body.get("analyst") == null ? "analyst" : String.valueOf(body.get("analyst")));
            return ResponseEntity.ok(Map.of("id", v.getId()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("verdict failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Verdict failed"));
        }
    }

    @GetMapping("/reliability")
    public ResponseEntity<?> reliability(@RequestParam("score") double score) {
        if (!Double.isFinite(score) || score < 0.0 || score > 1.0) {
            return ResponseEntity.badRequest().body(Map.of("error", "score must be within [0,1]"));
        }
        return ResponseEntity.ok(calibration.reliability(score));
    }

    @GetMapping("/ece")
    public ResponseEntity<?> ece() {
        try {
            return ResponseEntity.ok(calibration.ece());
        } catch (Exception ex) {
            log.error("ece failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "ECE failed"));
        }
    }
}
