package com.military.intelligence.controller;

import com.military.intelligence.domain.StandingWatch;
import com.military.intelligence.repository.StandingWatchRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Phase 4: standing queries — watch(bbox, change>thr, FIRMS radius). Polling/fusion lands Phase 4.1. */
@RestController
@RequestMapping("/api/v1/intelligence/watches")
public class WatchesController {
    private static final Logger log = LoggerFactory.getLogger(WatchesController.class);
    private final StandingWatchRepository repo;

    public WatchesController(StandingWatchRepository repo) { this.repo = repo; }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody StandingWatch w) {
        try {
            if (w.getMinLat() == null || w.getMaxLat() == null || w.getMinLon() == null || w.getMaxLon() == null)
                return ResponseEntity.badRequest().body(Map.of("error", "bbox required"));
            if (!Double.isFinite(w.getMinLat()) || !Double.isFinite(w.getMaxLat())
                    || !Double.isFinite(w.getMinLon()) || !Double.isFinite(w.getMaxLon()))
                return ResponseEntity.badRequest().body(Map.of("error", "bbox must be finite numbers"));
            if (w.getMinLat() > w.getMaxLat() || w.getMinLon() > w.getMaxLon())
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid bbox"));
            if (w.getMinLat() < -90 || w.getMaxLat() > 90 || w.getMinLon() < -180 || w.getMaxLon() > 180)
                return ResponseEntity.badRequest().body(Map.of("error", "bbox out of range"));
            if (w.getName() != null && w.getName().length() > 128)
                return ResponseEntity.badRequest().body(Map.of("error", "name too long (max 128)"));
            if (w.getChangeThreshold() != null
                    && (!Float.isFinite(w.getChangeThreshold())
                        || w.getChangeThreshold() < 0.0f || w.getChangeThreshold() > 1.0f))
                return ResponseEntity.badRequest().body(Map.of("error", "changeThreshold must be 0..1"));
            if (w.getFirmsRadiusKm() != null
                    && (!Double.isFinite(w.getFirmsRadiusKm())
                        || w.getFirmsRadiusKm() < 0.0 || w.getFirmsRadiusKm() > 100.0))
                return ResponseEntity.badRequest().body(Map.of("error", "firmsRadiusKm must be 0..100"));
            w.setId(UUID.randomUUID());
            w.setCreatedAt(new Timestamp(System.currentTimeMillis()));
            if (w.getActive() == null) w.setActive(true);
            if (w.getChangeThreshold() == null) w.setChangeThreshold(0.3f);
            if (w.getFirmsRadiusKm() == null) w.setFirmsRadiusKm(5.0f);
            var saved = repo.save(w);
            return ResponseEntity.ok(Map.of("watchId", saved.getId()));
        } catch (Exception e) {
            log.error("watch create failed", e);
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to create watch"));
        }
    }

    @GetMapping
    public ResponseEntity<?> list() {
        try {
            List<StandingWatch> all = repo.findByActiveTrue();
            return ResponseEntity.ok(all.size() > 100 ? all.subList(0, 100) : all);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", "Failed to list watches"));
        }
    }
}
