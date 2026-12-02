package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.SourceReliabilityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * per-case reliability ledger (grades + live track records +
 * ceilings). Read-only except through analyst grading on /sources.
 */
@RestController
@RequestMapping("/api/v1/intelligence/investigations")
public class ReliabilityController {

    private static final Logger log = LoggerFactory.getLogger(ReliabilityController.class);

    private final InvestigationRepository investigations;
    private final SourceReliabilityService reliability;

    public ReliabilityController(InvestigationRepository investigations,
                                 SourceReliabilityService reliability) {
        this.investigations = investigations;
        this.reliability = reliability;
    }

    @GetMapping("/{id}/reliability")
    public ResponseEntity<?> ledger(@PathVariable("id") UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        try {
            return ResponseEntity.ok(reliability.ledger(id));
        } catch (Exception ex) {
            log.error("reliability ledger failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "reliability failed"));
        }
    }
}
