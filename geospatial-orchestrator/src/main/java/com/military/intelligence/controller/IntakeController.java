package com.military.intelligence.controller;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.service.IntakeService;
import com.military.intelligence.service.RateLimitService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** Item 4: lawful multi-source intake. No credentials, no private sources, no scraping. */
@RestController
@RequestMapping("/api/v1/intelligence/intake")
public class IntakeController {

    private static final Logger log = LoggerFactory.getLogger(IntakeController.class);
    private final IntakeService intake;
    private final RateLimitService limits;

    public IntakeController(IntakeService intake, RateLimitService limits) {
        this.intake = intake;
        this.limits = limits;
    }

    private ResponseEntity<?> limited(jakarta.servlet.http.HttpServletRequest request, String route) {
        var d = limits.allow("intake:" + route + ":" + RateLimitService.clientIp(request),
                30, Duration.ofMinutes(1));
        if (!d.allowed()) {
            return ResponseEntity.status(429).body(RateLimitService.limited());
        }
        return null;
    }

    private static UUID invId(Map<String, ?> body) {
        Object v = body.get("investigationId");
        return v == null || String.valueOf(v).isBlank() ? null : UUID.fromString(String.valueOf(v));
    }

    private static Map<String, Object> summary(Evidence e) {
        return Map.of("id", e.getId(), "sourceType", e.getSourceType(),
                "ingestMethod", e.getIngestMethod(), "strength", e.getStrength(),
                "synthetic", Boolean.TRUE.equals(e.getSynthetic()));
    }

    @PostMapping("/document")
    public ResponseEntity<?> document(@RequestBody Map<String, Object> body,
                                      jakarta.servlet.http.HttpServletRequest request) {
        var stop = limited(request, "document");
        if (stop != null) return stop;
        try {
            return ResponseEntity.ok(summary(intake.intakeDocument(invId(body), body)));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("document intake failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Document intake failed"));
        }
    }

    @PostMapping("/structured")
    public ResponseEntity<?> structured(@RequestParam("file") MultipartFile file,
                                        @RequestParam(value = "investigationId", required = false) String inv,
                                        @RequestParam(value = "publisher", required = false) String publisher,
                                        jakarta.servlet.http.HttpServletRequest request) {
        var stop = limited(request, "structured");
        if (stop != null) return stop;
        try {
            UUID iid = inv == null || inv.isBlank() ? null : UUID.fromString(inv);
            return ResponseEntity.ok(summary(intake.intakeStructured(iid, file, publisher)));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("structured intake failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Structured intake failed"));
        }
    }

    @PostMapping("/observation")
    public ResponseEntity<?> observation(@RequestBody Map<String, Object> body,
                                         jakarta.servlet.http.HttpServletRequest request) {
        var stop = limited(request, "observation");
        if (stop != null) return stop;
        try {
            return ResponseEntity.ok(summary(intake.intakeObservation(invId(body), body)));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("observation intake failed", ex);
            return ResponseEntity.internalServerError().body(Map.of("error", "Observation intake failed"));
        }
    }
}
