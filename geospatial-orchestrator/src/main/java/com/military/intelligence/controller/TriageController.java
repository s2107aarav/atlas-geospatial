package com.military.intelligence.controller;

import com.military.intelligence.service.TriageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Batch 2: spectral-delta triage between two completed missions. */
@RestController
@RequestMapping("/api/v1/intelligence/triage")
public class TriageController {

    private static final Logger log = LoggerFactory.getLogger(TriageController.class);
    private final TriageService triage;

    public TriageController(TriageService triage) {
        this.triage = triage;
    }

    @PostMapping("/delta")
    public ResponseEntity<?> delta(@RequestBody Map<String, String> body) {
        try {
            return ResponseEntity.ok(triage.delta(
                    UUID.fromString(String.valueOf(body.get("taskA"))), UUID.fromString(String.valueOf(body.get("taskB")))));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("triage delta failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Triage failed"));
        }
    }

    @PostMapping("/propose")
    public ResponseEntity<?> propose(@RequestBody Map<String, String> body) {
        try {
            double ndviT = body.get("ndviThreshold") != null
                    ? Double.parseDouble(body.get("ndviThreshold")) : 0.15;
            double ndwiT = body.get("ndwiThreshold") != null
                    ? Double.parseDouble(body.get("ndwiThreshold")) : 0.15;
            return ResponseEntity.ok(triage.propose(
                    UUID.fromString(String.valueOf(body.get("taskA"))), UUID.fromString(String.valueOf(body.get("taskB"))), ndviT, ndwiT));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("triage propose failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Triage failed"));
        }
    }
}
