package com.military.intelligence.controller;

import com.military.intelligence.repository.SourceRecordRepository;
import com.military.intelligence.service.SourceReliabilityService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** E7: source registry reads + analyst-editable reliability notes. */
@RestController
@RequestMapping("/api/v1/intelligence/sources")
public class RegistryController {

    private final SourceRecordRepository registry;
    private final SourceReliabilityService reliability;

    public RegistryController(SourceRecordRepository registry,
                              SourceReliabilityService reliability) {
        this.registry = registry;
        this.reliability = reliability;
    }

    @GetMapping
    public ResponseEntity<?> list() {
        return ResponseEntity.ok(registry.findAll());
    }

    @PatchMapping("/{name}")
    public ResponseEntity<?> annotate(@PathVariable("name") String name,
                                      @RequestBody Map<String, String> body) {
        var rec = registry.findById(name).orElse(null);
        if (rec == null) return ResponseEntity.status(404).body(Map.of("error", "source not known"));
        String note = body.get("reliabilityNote");
        if (note == null || note.isBlank() || note.length() > 2000) {
            return ResponseEntity.badRequest().body(Map.of("error", "reliabilityNote 1..2000 chars required"));
        }
        rec.setReliabilityNote(note.trim());
        registry.save(rec);
        return ResponseEntity.ok(Map.of("name", rec.getName()));
    }

    /** Phase 9: analyst sets an Admiralty grade with a recorded reason. */
    @PatchMapping("/{name}/grade")
    public ResponseEntity<?> grade(@PathVariable("name") String name,
                                   @RequestBody Map<String, String> body) {
        try {
            var rec = reliability.grade(name, body.get("reliability"),
                    body.get("analyst"), body.get("reason"));
            return ResponseEntity.ok(Map.of("name", rec.getName(),
                    "reliability", rec.getReliability()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }
}
