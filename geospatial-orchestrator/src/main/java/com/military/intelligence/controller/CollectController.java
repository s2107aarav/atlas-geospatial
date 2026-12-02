package com.military.intelligence.controller;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.collector.GdeltCollector;
import com.military.intelligence.service.collector.FirmsCollector;
import com.military.intelligence.service.collector.OpenMeteoCollector;
import com.military.intelligence.service.collector.OverpassCollector;
import com.military.intelligence.service.collector.RateLimitedException;
import com.military.intelligence.service.RateLimitService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Batch 8 + Phase 12: keyless live collection (GDELT reports, Open-Meteo
 *  context, Overpass OSM features) plus keyed FIRMS thermal pulls.
 *  ADS-B/AIS stay honestly unwired (movement-data access). Every pull
 *  persists rows; failures are explicit, never silent skips. */
@RestController
@RequestMapping("/api/v1/intelligence/collect")
public class CollectController {

    private static final Logger log = LoggerFactory.getLogger(CollectController.class);

    private final InvestigationRepository investigations;
    private final EvidenceRepository evidence;
    private final GdeltCollector gdelt;
    private final OpenMeteoCollector weather;
    private final OverpassCollector overpass;
    private final FirmsCollector firms;
    private final RateLimitService limits;

    public CollectController(InvestigationRepository investigations, EvidenceRepository evidence,
                             GdeltCollector gdelt, OpenMeteoCollector weather,
                             OverpassCollector overpass, FirmsCollector firms,
                             RateLimitService limits) {
        this.investigations = investigations;
        this.evidence = evidence;
        this.gdelt = gdelt;
        this.weather = weather;
        this.overpass = overpass;
        this.firms = firms;
        this.limits = limits;
    }

    private UUID invId(Map<String, ?> body) {
        Object v = body.get("investigationId");
        UUID iid = v == null || String.valueOf(v).isBlank() ? null : UUID.fromString(String.valueOf(v));
        if (iid != null && !investigations.existsById(iid)) {
            throw new IllegalArgumentException("investigation not found");
        }
        return iid;
    }

    private static Map<String, Object> summary(Evidence e) {
        return Map.of("id", e.getId(), "sourceType", e.getSourceType(),
                "ingestMethod", e.getIngestMethod(), "synthetic", false);
    }

    private ResponseEntity<?> limited(jakarta.servlet.http.HttpServletRequest request, String route) {
        // upstream-friendly: GDELT throttles ~1/5s, Overpass fair-use ~1/s, FIRMS keyed
        var d = limits.allow("collect:" + route + ":" + RateLimitService.clientIp(request),
                12, java.time.Duration.ofMinutes(1));
        if (!d.allowed()) {
            return ResponseEntity.status(429).body(RateLimitService.limited());
        }
        return null;
    }

    @PostMapping("/gdelt")
    public ResponseEntity<?> gdelt(@RequestBody Map<String, Object> body,
                                   jakarta.servlet.http.HttpServletRequest request) {
        var stop = limited(request, "gdelt");
        if (stop != null) return stop;
        try {
            UUID iid = invId(body);
            String query = body.get("query") == null ? null : String.valueOf(body.get("query"));
            String span = body.get("timespan") == null ? null : String.valueOf(body.get("timespan"));
            List<Evidence> rows = gdelt.collectMany(iid, query, span);
            evidence.saveAll(rows);
            return ResponseEntity.ok(Map.of("collected", rows.size(),
                    "rows", rows.stream().map(CollectController::summary).collect(Collectors.toList())));
        } catch (RateLimitedException ex) {
            return ResponseEntity.status(429).body(Map.of("error", ex.getMessage()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("gdelt collect failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "GDELT unavailable"));
        }
    }

    @PostMapping("/weather")
    public ResponseEntity<?> weather(@RequestBody Map<String, Object> body,
                                     jakarta.servlet.http.HttpServletRequest request) {
        var stop = limited(request, "weather");
        if (stop != null) return stop;
        try {
            UUID iid = invId(body);
            Evidence row = weather.collect(iid, body);
            evidence.save(row);
            return ResponseEntity.ok(summary(row));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("weather collect failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "Weather source unavailable"));
        }
    }

    @PostMapping("/overpass")
    public ResponseEntity<?> overpass(@RequestBody Map<String, Object> body,
                                      jakarta.servlet.http.HttpServletRequest request) {
        var stop = limited(request, "overpass");
        if (stop != null) return stop;
        try {
            UUID iid = invId(body);
            String bbox = body.get("bbox") == null ? null : String.valueOf(body.get("bbox"));
            @SuppressWarnings("unchecked")
            List<String> tags = body.get("tags") == null ? null : ((List<?>) body.get("tags")).stream()
                    .map(String::valueOf).collect(Collectors.toList());
            List<Evidence> rows = overpass.collectMany(iid, bbox, tags);
            evidence.saveAll(rows);
            return ResponseEntity.ok(Map.of("collected", rows.size(),
                    "rows", rows.stream().map(CollectController::summary).collect(Collectors.toList())));
        } catch (RateLimitedException ex) {
            return ResponseEntity.status(429).body(Map.of("error", ex.getMessage()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("overpass collect failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "Overpass unavailable"));
        }
    }

    @PostMapping("/firms")
    public ResponseEntity<?> firms(@RequestBody Map<String, Object> body,
                                   jakarta.servlet.http.HttpServletRequest request) {
        var stop = limited(request, "firms");
        if (stop != null) return stop;
        try {
            UUID iid = invId(body);
            String area = body.get("area") == null ? null : String.valueOf(body.get("area"));
            String source = body.get("source") == null ? null : String.valueOf(body.get("source"));
            int days = body.get("dayRange") == null ? 2 : Integer.parseInt(String.valueOf(body.get("dayRange")));
            String date = body.get("date") == null ? null : String.valueOf(body.get("date"));
            List<Evidence> rows = firms.collectMany(iid, area, source, days, date);
            evidence.saveAll(rows);
            return ResponseEntity.ok(Map.of("collected", rows.size(),
                    "rows", rows.stream().map(CollectController::summary).collect(Collectors.toList())));
        } catch (RateLimitedException ex) {
            return ResponseEntity.status(429).body(Map.of("error", ex.getMessage()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("firms collect failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "FIRMS unavailable"));
        }
    }
}
