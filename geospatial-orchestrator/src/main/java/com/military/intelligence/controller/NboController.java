package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.NextBestObservationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Next-best-observation: deterministic collection prioritization per investigation. */
@RestController
@RequestMapping("/api/v1/intelligence/investigations")
public class NboController {

    private static final Logger log = LoggerFactory.getLogger(NboController.class);

    private final InvestigationRepository investigations;
    private final NextBestObservationService nbo;

    public NboController(InvestigationRepository investigations, NextBestObservationService nbo) {
        this.investigations = investigations;
        this.nbo = nbo;
    }

    @GetMapping("/{id}/next-best-observation")
    public ResponseEntity<?> rank(@PathVariable("id") UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        try {
            return ResponseEntity.ok(nbo.rank(id));
        } catch (Exception ex) {
            log.error("nbo failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "NBO failed"));
        }
    }
}
