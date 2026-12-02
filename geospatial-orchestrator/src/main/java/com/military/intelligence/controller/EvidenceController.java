package com.military.intelligence.controller;

import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.service.EvidenceAssignmentService;
import com.military.intelligence.service.EvidenceQuarantineService;
import com.military.intelligence.service.TextEmbeddingService;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Item 3: evidence tray reads + quarantine pre-check for the workspace. */
@RestController
@RequestMapping("/api/v1/intelligence/evidence")
public class EvidenceController {

    private final EvidenceRepository evidence;
    private final EvidenceQuarantineService quarantine;
    private final TextEmbeddingService textEmbeddings;
    private final EvidenceAssignmentService assignments;

    public EvidenceController(EvidenceRepository evidence, EvidenceQuarantineService quarantine,
                              TextEmbeddingService textEmbeddings, EvidenceAssignmentService assignments) {
        this.evidence = evidence;
        this.quarantine = quarantine;
        this.textEmbeddings = textEmbeddings;
        this.assignments = assignments;
    }

    @GetMapping("/recent")
    public ResponseEntity<?> recent(@RequestParam(value = "investigationId", required = false) UUID investigationId) {
        var pagination = PageRequest.of(0, 50, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by("id")));
        var page = investigationId == null ? evidence.findAll(pagination)
                : evidence.findByInvestigationId(investigationId, pagination);
        return ResponseEntity.ok(page.getContent());
    }

    @GetMapping("/{id}/attach-check")
    public ResponseEntity<?> attachCheck(@PathVariable("id") UUID id) {
        var v = quarantine.canAttachToAssessment(id);
        if (v.allowed()) return ResponseEntity.ok(Map.of("allowed", true));
        return ResponseEntity.status(422).body(Map.of("allowed", false, "reason", v.reason()));
    }

    /** File a case-local derivative while retaining the original inbox commitment. */
    @PostMapping("/{id}/assign")
    public ResponseEntity<?> assign(@PathVariable("id") UUID id, @RequestBody Map<String, String> body) {
        String requested = body.get("investigationId");
        UUID investigationId;
        try {
            if (requested == null) throw new IllegalArgumentException("missing investigationId");
            investigationId = UUID.fromString(requested);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", "invalid investigationId"));
        }
        var filed = assignments.assign(id, investigationId);
        return ResponseEntity.ok(Map.of("id", filed.getId(), "investigationId", investigationId));
    }

    /** Batch 7: embed one row's stored text (MiniLM, pretrained-only). */
    @PostMapping("/{id}/embed-text")
    public ResponseEntity<?> embedText(@PathVariable("id") UUID id) {
        try {
            int chunks = textEmbeddings.embedEvidence(id);
            return ResponseEntity.ok(Map.of("id", id, "chunks", chunks));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            return ResponseEntity.status(502).body(Map.of("error", "Text embedding unavailable"));
        }
    }
}
