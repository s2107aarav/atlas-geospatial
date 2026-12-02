package com.military.intelligence.controller;

import com.military.intelligence.domain.PlannedAction;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.PlanningService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * propose → analyst decides → deterministic execution.
 * The planner never executes anything by itself; execution runs only
 * bound collectors after explicit approval. Every transition journaled.
 */
@RestController
@RequestMapping("/api/v1/intelligence/investigations/{id}/plan")
public class PlanController {

    private static final Logger log = LoggerFactory.getLogger(PlanController.class);

    private final InvestigationRepository investigations;
    private final PlanningService planning;

    public PlanController(InvestigationRepository investigations, PlanningService planning) {
        this.investigations = investigations;
        this.planning = planning;
    }

    private ResponseEntity<?> requireInvestigation(UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        return null;
    }

    private static Map<String, Object> summary(PlannedAction p) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("kind", p.getKind());
        m.put("status", p.getStatus());
        m.put("rationale", p.getRationale());
        m.put("expectedGain", p.getExpectedGain());
        m.put("params", p.getParams());
        m.put("gapId", p.getGapId());
        m.put("decidedBy", p.getDecidedBy());
        m.put("resultEvidence", p.getResultEvidenceIds() == null ? List.of()
                : List.of(p.getResultEvidenceIds()));
        m.put("error", p.getError());
        return m;
    }

    @PostMapping("/propose")
    public ResponseEntity<?> propose(@PathVariable("id") UUID id,
                                     @RequestBody(required = false) Map<String, Object> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            UUID h1 = body != null && body.get("h1") != null ? UUID.fromString(String.valueOf(body.get("h1"))) : null;
            UUID h2 = body != null && body.get("h2") != null ? UUID.fromString(String.valueOf(body.get("h2"))) : null;
            List<PlannedAction> out = planning.propose(id, h1, h2);
            return ResponseEntity.ok(Map.of("method", PlanningService.METHOD,
                    "actions", out.stream().map(PlanController::summary).collect(Collectors.toList())));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("plan propose failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Propose failed"));
        }
    }

    @GetMapping
    public ResponseEntity<?> list(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(planning.list(id).stream()
                .map(PlanController::summary).collect(Collectors.toList()));
    }

    @PostMapping("/actions/{aid}/decide")
    public ResponseEntity<?> decide(@PathVariable("id") UUID id,
                                    @PathVariable("aid") UUID aid,
                                    @RequestBody Map<String, Object> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            boolean approve = Boolean.TRUE.equals(body.get("approve"));
            String analyst = body.get("analyst") == null ? null : String.valueOf(body.get("analyst"));
            if (body.get("params") != null && !(body.get("params") instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("params must be an object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> override = (Map<String, Object>) body.get("params");
            PlannedAction p = planning.decide(id, aid, approve, analyst, override);
            return ResponseEntity.ok(summary(p));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("plan decide failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Decide failed"));
        }
    }

    @PostMapping("/actions/{aid}/execute")
    public ResponseEntity<?> execute(@PathVariable("id") UUID id,
                                     @PathVariable("aid") UUID aid) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            PlannedAction p = planning.execute(id, aid);
            return ResponseEntity.ok(Map.of("action", summary(p),
                    "recompute", planning.recompute(id)));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("plan execute failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Execute failed"));
        }
    }

    @GetMapping("/recompute")
    public ResponseEntity<?> recompute(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(planning.recompute(id));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }
}
