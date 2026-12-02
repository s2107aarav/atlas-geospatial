package com.military.intelligence.controller;

import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.GapService;
import com.military.intelligence.service.HypothesisService;
import com.military.intelligence.service.JournalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Item 3: hypotheses (analyst-owned status), evidence stances with quarantine,
 *  contradiction surfacing, and collection gaps. */
@RestController
public class HypothesesController {

    private static final Logger log = LoggerFactory.getLogger(HypothesesController.class);

    private final InvestigationRepository investigations;
    private final HypothesisService hypotheses;
    private final GapService gaps;
    private final JournalService journal;

    public HypothesesController(InvestigationRepository investigations,
                                HypothesisService hypotheses, GapService gaps,
                                JournalService journal) {
        this.investigations = investigations;
        this.hypotheses = hypotheses;
        this.gaps = gaps;
        this.journal = journal;
    }

    private ResponseEntity<?> requireInvestigation(UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        return null;
    }

    @PostMapping("/api/v1/intelligence/investigations/{id}/hypotheses")
    public ResponseEntity<?> create(@PathVariable("id") UUID id,
                                    @RequestBody Map<String, String> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            // Devil's advocate path: training-only counter-hypothesis, stays OPEN.
            if ("AUTO_RED_TEAM".equals(body.get("origin"))) {
                Hypothesis h = hypotheses.createRedTeam(id, body.get("statement"),
                        body.getOrDefault("analyst", "analyst"));
                journal.appendQuiet(id, body.getOrDefault("analyst", "analyst"),
                        "RED_TEAM_CREATED", String.valueOf(h.getId()));
                return ResponseEntity.ok(Map.of("id", h.getId(), "status", h.getStatus(),
                        "origin", h.getOrigin()));
            }
            Hypothesis h = hypotheses.create(id, body.get("statement"),
                    body.get("status"), body.getOrDefault("analyst", "analyst"));
            return ResponseEntity.ok(Map.of("id", h.getId(), "status", h.getStatus()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("createHypothesis failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to create hypothesis"));
        }
    }

    @GetMapping("/api/v1/intelligence/investigations/{id}/hypotheses")
    public ResponseEntity<?> list(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(hypotheses.list(id));
    }

    @GetMapping("/api/v1/intelligence/hypotheses/{hid}")
    public ResponseEntity<?> detail(@PathVariable("hid") UUID hid) {
        try {
            return ResponseEntity.ok(hypotheses.detail(hid));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(404).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/api/v1/intelligence/hypotheses/{hid}/evidence")
    public ResponseEntity<?> link(@PathVariable("hid") UUID hid,
                                  @RequestBody Map<String, String> body) {
        try {
            String analyst = body.getOrDefault("analyst", "analyst");
            hypotheses.linkEvidence(hid, UUID.fromString(String.valueOf(body.get("evidenceId"))),
                    body.get("stance"), body.get("note"), analyst, body.get("strength"));
            journal.appendQuiet(hypotheses.investigationOf(hid),
                    analyst, "EVIDENCE_LINKED", hid + " " + body.get("stance") + " " + body.get("evidenceId"));
            return ResponseEntity.ok(Map.of("status", "linked"));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (IllegalStateException ex) {
            // Quarantine denial: 422, explicit reason, never silent.
            return ResponseEntity.status(422).body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("linkEvidence failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to link evidence"));
        }
    }

    @PostMapping("/api/v1/intelligence/hypotheses/{hid}/status")
    public ResponseEntity<?> setStatus(@PathVariable("hid") UUID hid,
                                       @RequestBody Map<String, String> body) {
        try {
            String analyst = body.getOrDefault("analyst", "analyst");
            Hypothesis h = hypotheses.setStatus(hid, body.get("status"), analyst);
            journal.appendQuiet(h.getInvestigationId(), analyst,
                    "HYPOTHESIS_STATUS", hid + " -> " + h.getStatus());
            return ResponseEntity.ok(Map.of("id", h.getId(), "status", h.getStatus()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/api/v1/intelligence/investigations/{id}/gaps")
    public ResponseEntity<?> createGap(@PathVariable("id") UUID id,
                                       @RequestBody Map<String, String> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            var g = gaps.create(id, body.get("description"), body.get("neededType"),
                    body.get("neededTimeframe"), body.get("neededLocation"));
            return ResponseEntity.ok(Map.of("id", g.getId(), "status", g.getStatus()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/api/v1/intelligence/investigations/{id}/gaps")
    public ResponseEntity<?> gaps(@PathVariable("id") UUID id,
                                  @RequestParam(value = "suggest", defaultValue = "false") boolean suggest) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        if (suggest) {
            return ResponseEntity.ok(Map.of("gaps", gaps.list(id), "suggestions", gaps.suggest(id)));
        }
        return ResponseEntity.ok(gaps.list(id));
    }

    @PostMapping("/api/v1/intelligence/gaps/{gid}/address")
    public ResponseEntity<?> addressGap(@PathVariable("gid") UUID gid,
                                        @RequestBody(required = false) Map<String, String> body) {
        try {
            String analyst = body != null ? body.getOrDefault("analyst", "analyst") : "analyst";
            var g = gaps.address(gid);
            journal.appendQuiet(g.getInvestigationId(), analyst, "GAP_ADDRESSED", String.valueOf(gid));
            return ResponseEntity.ok(Map.of("id", g.getId(), "status", g.getStatus()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(404).body(Map.of("error", ex.getMessage()));
        }
    }
}
