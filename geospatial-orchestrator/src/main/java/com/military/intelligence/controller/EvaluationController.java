package com.military.intelligence.controller;

import com.military.intelligence.domain.EvaluationRun;
import com.military.intelligence.domain.EvaluationResult;
import com.military.intelligence.repository.EvaluationRunRepository;
import com.military.intelligence.repository.EvaluationResultRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.sql.Timestamp;

@RestController
@RequestMapping("/api/v1/intelligence/evaluations")
public class EvaluationController {

    private static final Logger log = LoggerFactory.getLogger(EvaluationController.class);

    private final EvaluationRunRepository runRepository;
    private final EvaluationResultRepository resultRepository;

    public EvaluationController(EvaluationRunRepository runRepository, EvaluationResultRepository resultRepository) {
        this.runRepository = runRepository;
        this.resultRepository = resultRepository;
    }

    @PostMapping("/run")
    public ResponseEntity<?> saveRun(@RequestBody EvaluationRun run) {
        try {
            if (run == null || run.getMode() == null) {
                return ResponseEntity.badRequest().body(Map.of("error", "Evaluation run data is missing or invalid"));
            }
            if (!isFinite01(run.getTop1Accuracy()) || !isFinite01(run.getTop3Accuracy())
                    || !isFinite01(run.getTop5Accuracy()) || !isFinite01(run.getMrr())) {
                return ResponseEntity.badRequest().body(Map.of("error", "Accuracy/MRR must be finite in [0,1]"));
            }
            float lat = run.getAverageLatencyMs();
            if (!Float.isFinite(lat) || lat < 0) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid latency"));
            }

            run.setId(UUID.randomUUID());
            run.setRunDate(new Timestamp(System.currentTimeMillis()));
            EvaluationRun saved = runRepository.save(run);
            return ResponseEntity.ok(Map.of("runId", saved.getId()));
        } catch (Exception e) {
            log.error("Failed to save evaluation run", e);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to save evaluation run"));
        }
    }

    @PostMapping("/results")
    public ResponseEntity<?> saveResults(@RequestBody List<EvaluationResult> results) {
        try {
            if (results == null || results.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("error", "Results list is empty"));
            }
            if (results.size() > 1000) {
                return ResponseEntity.badRequest().body(Map.of("error", "Results list exceeds 1000"));
            }
            for (EvaluationResult res : results) {
                if (res.getId() == null) {
                    res.setId(UUID.randomUUID());
                }
            }
            resultRepository.saveAll(results);
            return ResponseEntity.ok(Map.of("status", "success", "count", results.size()));
        } catch (Exception e) {
            log.error("Failed to save evaluation results", e);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to save evaluation results"));
        }
    }

    @GetMapping("/history")
    public ResponseEntity<?> getHistory(
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "50") int size) {
        try {
            size = Math.max(1, Math.min(100, size));
            page = Math.max(0, page);
            var pageable = org.springframework.data.domain.PageRequest.of(
                    page, size, Sort.by(Sort.Direction.DESC, "runDate"));
            return ResponseEntity.ok(runRepository.findAll(pageable).getContent());
        } catch (Exception e) {
            log.error("Failed to fetch evaluation history", e);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to fetch evaluation history"));
        }
    }

    private static boolean isFinite01(float v) {
        return Float.isFinite(v) && v >= 0.0f && v <= 1.0f;
    }
}
