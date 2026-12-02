package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.ReplayService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Export and verify read-only case snapshots. */
@RestController
@RequestMapping("/api/v1/intelligence")
public class ReplayController {

    private static final Logger log = LoggerFactory.getLogger(ReplayController.class);

    private final InvestigationRepository investigations;
    private final ReplayService replay;

    public ReplayController(InvestigationRepository investigations, ReplayService replay) {
        this.investigations = investigations;
        this.replay = replay;
    }

    @GetMapping("/investigations/{id}/replay/export")
    public ResponseEntity<?> exportBundle(@PathVariable("id") UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        try {
            return ResponseEntity.ok(replay.exportBundle(id));
        } catch (Exception ex) {
            log.error("replay export failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Export failed"));
        }
    }

    @PostMapping("/replay/verify")
    public ResponseEntity<?> verify(@RequestBody Map<String, Object> bundle) {
        try {
            return ResponseEntity.ok(replay.verifyBundle(bundle));
        } catch (Exception ex) {
            log.error("replay verify failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Verify failed"));
        }
    }

    @PostMapping("/replay/import")
    public ResponseEntity<?> importBundle() {
        return ResponseEntity.status(501).body(Map.of("error",
                "Replay snapshots are read-only. Database restoration requires an original database backup."));
    }
}
