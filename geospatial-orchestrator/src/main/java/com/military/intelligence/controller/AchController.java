package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.AchService;
import com.military.intelligence.service.JournalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** ACH matrix: rate cells, read diagnosticity-ranked matrix per investigation. */
@RestController
public class AchController {

    private static final Logger log = LoggerFactory.getLogger(AchController.class);

    private final AchService ach;
    private final InvestigationRepository investigations;
    private final JournalService journal;

    public AchController(AchService ach, InvestigationRepository investigations, JournalService journal) {
        this.ach = ach;
        this.investigations = investigations;
        this.journal = journal;
    }

    @PostMapping("/api/v1/intelligence/hypotheses/{hid}/ach")
    public ResponseEntity<?> rate(@PathVariable("hid") UUID hid,
                                  @RequestBody Map<String, String> body) {
        try {
            var cell = ach.rate(hid, UUID.fromString(String.valueOf(body.get("evidenceId"))),
                    body.get("rating"), body.get("rationale"),
                    body.getOrDefault("analyst", "analyst"));
            return ResponseEntity.ok(Map.of("hypothesisId", cell.getHypothesisId(),
                    "evidenceId", cell.getEvidenceId(), "rating", cell.getRating()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(422).body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("ach rate failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "ACH rating failed"));
        }
    }

    @GetMapping("/api/v1/intelligence/investigations/{id}/ach/matrix")
    public ResponseEntity<?> matrix(@PathVariable("id") UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        return ResponseEntity.ok(ach.matrix(id));
    }
}
