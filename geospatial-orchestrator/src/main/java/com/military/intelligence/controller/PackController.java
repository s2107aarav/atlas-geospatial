package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.EvidencePackService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Verifiable Evidence Pack v1: REAL-only STAC-lite + Merkle root + honesty manifest. */
@RestController
@RequestMapping("/api/v1/intelligence/investigations")
public class PackController {

    private static final Logger log = LoggerFactory.getLogger(PackController.class);

    private final InvestigationRepository investigations;
    private final EvidencePackService packs;

    public PackController(InvestigationRepository investigations, EvidencePackService packs) {
        this.investigations = investigations;
        this.packs = packs;
    }

    @GetMapping("/{id}/pack")
    public ResponseEntity<?> pack(@PathVariable("id") UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        try {
            return ResponseEntity.ok(packs.buildPack(id));
        } catch (Exception ex) {
            log.error("pack failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Pack failed"));
        }
    }
}
