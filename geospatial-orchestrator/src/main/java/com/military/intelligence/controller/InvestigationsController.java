package com.military.intelligence.controller;

import com.military.intelligence.domain.Investigation;
import com.military.intelligence.domain.ResolvedEntity;
import com.military.intelligence.domain.TimelineEvent;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.EntityResolutionService;
import com.military.intelligence.service.EventService;
import com.military.intelligence.service.GraphService;
import com.military.intelligence.service.JournalService;
import com.military.intelligence.service.CircularityService;
import com.military.intelligence.service.TextEmbeddingService;
import com.military.intelligence.service.ProductService;
import com.military.intelligence.service.RequirementService;
import com.military.intelligence.service.SignoffActionService;
import com.military.intelligence.service.SignoffService;
import com.military.intelligence.service.TemporalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Item 2: investigation/entity/event API. Hypotheses arrive in item 3. */
@RestController
@RequestMapping("/api/v1/intelligence/investigations")
public class InvestigationsController {

    private static final Logger log = LoggerFactory.getLogger(InvestigationsController.class);

    private final InvestigationRepository investigations;
    private final EntityResolutionService entities;
    private final EventService events;
    private final RequirementService requirements;
    private final GraphService graph;
    private final JournalService journal;
    private final TemporalService temporal;
    private final SignoffService signoff;
    private final SignoffActionService signoffAction;
    private final ProductService product;
    private final CircularityService circularity;
    private final TextEmbeddingService textEmbeddings;
    private final com.military.intelligence.service.EntityMatchService match;
    private final com.military.intelligence.service.TemporalContradictionService contradictions;

    public InvestigationsController(InvestigationRepository investigations,
                                    EntityResolutionService entities,
                                    EventService events,
                                    RequirementService requirements,
                                    GraphService graph,
                                    JournalService journal,
                                    TemporalService temporal,
                                    SignoffService signoff,
                                    SignoffActionService signoffAction,
                                    ProductService product,
                                    CircularityService circularity,
                                    TextEmbeddingService textEmbeddings,
                                    com.military.intelligence.service.EntityMatchService match,
                                    com.military.intelligence.service.TemporalContradictionService contradictions) {
        this.investigations = investigations;
        this.entities = entities;
        this.events = events;
        this.requirements = requirements;
        this.graph = graph;
        this.journal = journal;
        this.temporal = temporal;
        this.signoff = signoff;
        this.signoffAction = signoffAction;
        this.product = product;
        this.circularity = circularity;
        this.textEmbeddings = textEmbeddings;
        this.match = match;
        this.contradictions = contradictions;
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody Map<String, String> body) {
        String title = body.get("title");
        String question = body.get("question");
        if (title == null || title.isBlank() || question == null || question.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "title and question are required"));
        }
        Investigation inv = new Investigation();
        inv.setId(UUID.randomUUID());
        inv.setTitle(title.trim());
        inv.setQuestion(question.trim());
        inv.setStatus("OPEN");
        inv.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        investigations.save(inv);
        return ResponseEntity.ok(Map.of("id", inv.getId()));
    }

    @GetMapping
    public ResponseEntity<?> list() {
        var all = investigations.findAll();
        return ResponseEntity.ok(all.size() > 100 ? all.subList(0, 100) : all);
    }

    private ResponseEntity<?> requireInvestigation(UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        return null;
    }

    @PostMapping("/{id}/entities")
    public ResponseEntity<?> createEntity(@PathVariable("id") UUID id,
                                          @RequestBody Map<String, Object> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            String kind = (String) body.get("kind");
            String name = (String) body.get("canonicalName");
            @SuppressWarnings("unchecked")
            List<String> aliases = (List<String>) body.getOrDefault("aliases", List.of());
            String evidenceId = (String) body.get("evidenceId");
            String relation = (String) body.getOrDefault("relation", "MENTIONS");
            ResolvedEntity e = entities.create(id, kind, name,
                    aliases.stream().collect(Collectors.toSet()),
                    evidenceId != null ? UUID.fromString(evidenceId) : null, relation);
            return ResponseEntity.ok(Map.of("id", e.getId(), "resolution", e.getResolution()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("createEntity failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to create entity"));
        }
    }

    @PostMapping("/{id}/entities/merge")
    public ResponseEntity<?> mergeEntities(@PathVariable("id") UUID id,
                                           @RequestBody Map<String, String> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            ResolvedEntity keep = entities.merge(
                    UUID.fromString(String.valueOf(body.get("keepId"))), UUID.fromString(String.valueOf(body.get("dropId"))),
                    body.getOrDefault("analyst", "analyst"), body.get("reason"));
            return ResponseEntity.ok(Map.of("id", keep.getId(), "aliases", keep.getAliases()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("mergeEntities failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to merge entities"));
        }
    }

    @GetMapping("/{id}/entities")
    public ResponseEntity<?> listEntities(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(entities.list(id));
    }

    /** Phase 6: ranked joint-match candidates. Proposes only — merging stays
     * an explicit analyst action at POST /{id}/entities/merge. */
    @GetMapping("/{id}/entities/{eid}/candidates")
    public ResponseEntity<?> entityCandidates(@PathVariable("id") UUID id,
                                              @PathVariable("eid") UUID eid,
                                              @RequestParam(value = "limit", defaultValue = "10") int limit) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            if (entities.list(id).stream().noneMatch(e -> eid.equals(e.getId()))) {
                return ResponseEntity.notFound().build();
            }
            var out = match.candidates(eid, limit).stream().map(m -> Map.of(
                    "candidateId", m.candidateId(),
                    "resolution", m.resolution(),
                    "breakdown", m.breakdown(),
                    "reasons", m.reasons())).toList();
            return ResponseEntity.ok(out);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("entityCandidates failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "match failed"));
        }
    }

    @PostMapping("/{id}/events")
    public ResponseEntity<?> createEvent(@PathVariable("id") UUID id,
                                         @RequestBody Map<String, Object> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            String title = (String) body.get("title");
            String observedAt = (String) body.get("observedAt");
            String precision = (String) body.get("timePrecision");
            @SuppressWarnings("unchecked")
            List<String> vids = (List<String>) body.getOrDefault("evidenceIds", List.of());
            String justification = (String) body.get("justification");
            Timestamp observed = observedAt != null && !observedAt.isBlank()
                    ? Timestamp.from(Instant.parse(observedAt)) : null;
            TimelineEvent e = events.create(id, title, observed, precision,
                    vids.stream().map(UUID::fromString).collect(java.util.stream.Collectors.toList()),
                    justification);
            return ResponseEntity.ok(Map.of("id", e.getId()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("createEvent failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to create event"));
        }
    }

    @GetMapping("/{id}/timeline")
    public ResponseEntity<?> timeline(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(events.timeline(id));
    }

    @GetMapping("/{id}/graph")
    public ResponseEntity<?> graph(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(graph.graph(id));
        } catch (Exception ex) {
            log.error("graph failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Graph failed"));
        }
    }

    /** Phase 7: BFS evidence paths between two nodes (edges carry explanations). */
    @GetMapping("/{id}/graph/paths")
    public ResponseEntity<?> graphPaths(@PathVariable("id") UUID id,
                                        @RequestParam("from") String from,
                                        @RequestParam("to") String to,
                                        @RequestParam(value = "depth", defaultValue = "3") int depth) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            var g = graph.graph(id);
            var paths = com.military.intelligence.service.GraphService.paths(g, from, to, depth);
            return ResponseEntity.ok(Map.of("paths", paths, "count", paths.size()));
        } catch (Exception ex) {
            log.error("graphPaths failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Path search failed"));
        }
    }

    /** Phase 7: 1-hop neighborhood of a node (click-to-expand). */
    @GetMapping("/{id}/graph/expand")
    public ResponseEntity<?> graphExpand(@PathVariable("id") UUID id,
                                         @RequestParam("node") String node) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(
                    com.military.intelligence.service.GraphService.expand(graph.graph(id), node));
        } catch (Exception ex) {
            log.error("graphExpand failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Expand failed"));
        }
    }

    /** Phase 8: computed temporal contradictions. Always OPEN, never resolved
     * by the system — fix the evidence/events and the finding disappears. */
    @GetMapping("/{id}/contradictions")
    public ResponseEntity<?> contradictions(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(Map.of("findings", contradictions.analyze(id)));
        } catch (Exception ex) {
            log.error("contradictions failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Contradiction analysis failed"));
        }
    }

    @GetMapping("/{id}/journal")
    public ResponseEntity<?> journal(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(journal.list(id));
    }

    @GetMapping("/{id}/journal/verify")
    public ResponseEntity<?> verifyJournal(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(journal.verify(id));
    }

    @GetMapping("/{id}/product")
    public ResponseEntity<?> product(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(product.product(id));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(404).body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("product failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Product failed"));
        }
    }

    @GetMapping("/{id}/circularity")
    public ResponseEntity<?> circularity(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(Map.of("pairs", circularity.derivativePairs(id),
                    "threshold", CircularityService.DUPLICATE_THRESHOLD,
                    "policy", "candidates only; corroboration counts use connected components"));
        } catch (Exception ex) {
            log.error("circularity failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Circularity failed"));
        }
    }

    @PostMapping("/{id}/embed-texts")
    public ResponseEntity<?> embedTexts(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(textEmbeddings.embedMissing(id));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("embed-texts failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "Text embedding unavailable"));
        }
    }

    @GetMapping("/{id}/relations")
    public ResponseEntity<?> relations(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(temporal.relations(id));
        } catch (Exception ex) {
            log.error("relations failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Relations failed"));
        }
    }

    @GetMapping("/{id}/signoff-checklist")
    public ResponseEntity<?> signoffChecklist(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            return ResponseEntity.ok(signoff.checklist(id));
        } catch (Exception ex) {
            log.error("signoff checklist failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Checklist failed"));
        }
    }

    @PostMapping("/{id}/signoff")
    public ResponseEntity<?> signoff(@PathVariable("id") UUID id,
                                     @RequestBody Map<String, String> body) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        try {
            var s = signoffAction.decide(id, body.getOrDefault("analyst", "analyst"),
                    body.get("decision"), body.get("overrideReason"));
            return ResponseEntity.ok(Map.of("id", s.getId(), "decision", s.getDecision()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("signoff failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Sign-off failed"));
        }
    }

    @GetMapping("/{id}/signoffs")
    public ResponseEntity<?> signoffHistory(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(signoffAction.history(id));
    }

    @PostMapping("/{id}/requirements")
    public ResponseEntity<?> createRequirement(@PathVariable("id") UUID invId,
                                               @RequestBody Map<String, String> body) {
        var missing = requireInvestigation(invId);
        if (missing != null) return missing;
        try {
            var r = requirements.create(invId, body.get("code"), body.get("question"),
                    body.getOrDefault("analyst", "analyst"));
            return ResponseEntity.ok(Map.of("id", r.getId(), "status", r.getStatus()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/{id}/requirements")
    public ResponseEntity<?> listRequirements(@PathVariable("id") UUID id) {
        var missing = requireInvestigation(id);
        if (missing != null) return missing;
        return ResponseEntity.ok(requirements.list(id));
    }

    @PostMapping("/requirements/{rid}/status")
    public ResponseEntity<?> setRequirementStatus(@PathVariable("rid") UUID rid,
                                                  @RequestBody Map<String, String> body) {
        try {
            var r = requirements.setStatus(rid, body.get("status"),
                    body.getOrDefault("analyst", "analyst"));
            journal.appendQuiet(r.getInvestigationId(), body.getOrDefault("analyst", "analyst"),
                    "REQUIREMENT_STATUS", rid + " -> " + r.getStatus());
            return ResponseEntity.ok(Map.of("id", r.getId(), "status", r.getStatus()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }
}
