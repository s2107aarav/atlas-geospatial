package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.CopilotService;
import com.military.intelligence.service.GroundingService;
import com.military.intelligence.service.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Item 5: deterministic copilot over the investigation object. Read-only
 *  except for persisting its own MODEL_INFERENCE output rows. */
@RestController
@RequestMapping("/api/v1/intelligence/investigations/{id}/copilot")
public class CopilotController {

    private static final Logger log = LoggerFactory.getLogger(CopilotController.class);

    private final InvestigationRepository investigations;
    private final CopilotService copilot;
    private final LlmProvider llm;
    private final GroundingService grounding;

    public CopilotController(InvestigationRepository investigations,
                             CopilotService copilot, LlmProvider llm,
                             GroundingService grounding) {
        this.investigations = investigations;
        this.copilot = copilot;
        this.llm = llm;
        this.grounding = grounding;
    }

    private ResponseEntity<?> requireInvestigation(UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        return null;
    }

    @PostMapping("/summary")
    public ResponseEntity<?> summary(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(copilot.summarize(id));
        } catch (Exception ex) {
            log.error("copilot summary failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Summary failed"));
        }
    }

    @PostMapping("/propose-gaps")
    public ResponseEntity<?> proposeGaps(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(copilot.proposeGaps(id));
        } catch (Exception ex) {
            log.error("copilot propose-gaps failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Gap proposal failed"));
        }
    }

    @PostMapping("/propose-hypotheses")
    public ResponseEntity<?> proposeHypotheses(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(copilot.proposeHypotheses(id));
        } catch (Exception ex) {
            log.error("copilot propose-hypotheses failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Hypothesis proposal failed"));
        }
    }

    @PostMapping("/draft")
    public ResponseEntity<?> draft(@PathVariable("id") UUID id,
                                   @RequestBody(required = false) Map<String, Object> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            @SuppressWarnings("unchecked")
            List<String> raw = body != null ? (List<String>) body.getOrDefault("hypothesisIds", List.of()) : List.of();
            // Generative path: only with a configured model, same grounding gate.
            if (body != null && Boolean.TRUE.equals(body.get("generative"))) {
                if (!llm.isConfigured()) {
                    return ResponseEntity.badRequest().body(Map.of(
                            "error", "no generative model configured",
                            "unavailable", true));
                }
                var checked = grounding.groundedDraft(id, llm, Map.of("investigationId", id.toString()));
                return ResponseEntity.ok(Map.of("sentences", checked.accepted().stream().map(s -> Map.of(
                        "tag", s.tag().name(), "text", s.text(),
                        "evidenceIds", s.evidenceIds().stream().map(UUID::toString).collect(Collectors.toList())
                )).collect(Collectors.toList())));
            }
            List<UUID> hids = raw.stream().map(UUID::fromString).collect(Collectors.toList());
            return ResponseEntity.ok(copilot.draft(id, hids));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("copilot draft failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Draft failed"));
        }
    }

    @GetMapping("/grounding")
    public ResponseEntity<?> grounding(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(grounding.metrics(id));
        } catch (Exception ex) {
            log.error("grounding metrics failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Grounding metrics failed"));
        }
    }

    @GetMapping("/model-status")
    public ResponseEntity<?> modelStatus(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(Map.of(
                "deterministicCopilot", true,
                "generativeModelConfigured", llm.isConfigured(),
                "policy", llm.isConfigured()
                        ? "generative drafts validated statement-by-statement; INSUFFICIENT_EVIDENCE when thin"
                        : "no generative model configured; deterministic evidence-bound outputs only"));
    }
}
