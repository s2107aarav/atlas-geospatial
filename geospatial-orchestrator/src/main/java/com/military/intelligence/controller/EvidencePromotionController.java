package com.military.intelligence.controller;

import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.service.EvidencePromotionService;
import com.military.intelligence.service.JournalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** UNVERIFIED → REAL: signed human promotion with justification. SYNTHETIC never promotable. */
@RestController
@RequestMapping("/api/v1/intelligence/evidence")
public class EvidencePromotionController {

    private static final Logger log = LoggerFactory.getLogger(EvidencePromotionController.class);

    private final EvidencePromotionService promotions;
    private final EvidenceRepository evidence;
    private final JournalService journal;

    public EvidencePromotionController(EvidencePromotionService promotions,
                                       EvidenceRepository evidence, JournalService journal) {
        this.promotions = promotions;
        this.evidence = evidence;
        this.journal = journal;
    }

    @PostMapping("/{id}/promote")
    public ResponseEntity<?> promote(@PathVariable("id") UUID id,
                                     @RequestBody Map<String, String> body) {
        try {
            String reviewer = body.getOrDefault("reviewer", body.getOrDefault("analyst", "analyst"));
            var p = promotions.promote(id, reviewer, body.get("justification"));
            var iid = evidence.findById(id).map(e -> e.getInvestigationId()).orElse(null);
            if (iid != null) {
                journal.appendQuiet(iid, reviewer, "EVIDENCE_PROMOTED", id + " -> REAL");
            }
            return ResponseEntity.ok(Map.of("evidenceId", p.getEvidenceId(), "tier", "REAL"));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(422).body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("promote failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Promotion failed"));
        }
    }
}
