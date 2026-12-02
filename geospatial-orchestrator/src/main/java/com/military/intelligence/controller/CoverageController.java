package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.CoverageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Coverage lite: collection-level blindness grade + cycle-estimated revisit windows. */
@RestController
@RequestMapping("/api/v1/intelligence/investigations")
public class CoverageController {

    private static final Logger log = LoggerFactory.getLogger(CoverageController.class);

    private final InvestigationRepository investigations;
    private final CoverageService coverage;

    public CoverageController(InvestigationRepository investigations, CoverageService coverage) {
        this.investigations = investigations;
        this.coverage = coverage;
    }

    @GetMapping("/{id}/coverage")
    public ResponseEntity<?> coverage(@PathVariable("id") UUID id,
                                      @RequestParam(value = "lat", required = false) Double lat,
                                      @RequestParam(value = "lon", required = false) Double lon) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        try {
            return ResponseEntity.ok(coverage.coverage(id, lat, lon));
        } catch (Exception ex) {
            log.error("coverage failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Coverage failed"));
        }
    }
}
