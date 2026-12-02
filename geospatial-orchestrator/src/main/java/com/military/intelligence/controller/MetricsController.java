package com.military.intelligence.controller;

import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.MetricsService;
import com.military.intelligence.service.RubricService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Item 6: live honesty metrics per investigation. */
@RestController
@RequestMapping("/api/v1/intelligence/investigations/{id}/metrics")
public class MetricsController {

    private final InvestigationRepository investigations;
    private final MetricsService metrics;
    private final RubricService rubric;

    public MetricsController(InvestigationRepository investigations,
                             MetricsService metrics, RubricService rubric) {
        this.investigations = investigations;
        this.metrics = metrics;
        this.rubric = rubric;
    }

    @GetMapping
    public ResponseEntity<?> get(@PathVariable("id") UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        try {
            return ResponseEntity.ok(metrics.investigationMetrics(id));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", "Metrics failed"));
        }
    }

    @GetMapping("/rubric")
    public ResponseEntity<?> getRubric(@PathVariable("id") UUID id) {
        if (!investigations.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("error", "investigation not found"));
        }
        try {
            return ResponseEntity.ok(rubric.evaluate(id));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", "Rubric failed"));
        }
    }
}
