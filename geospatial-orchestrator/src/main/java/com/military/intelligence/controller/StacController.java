package com.military.intelligence.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.StacScene;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.repository.StacSceneRepository;
import com.military.intelligence.service.CdseStacService;
import com.military.intelligence.service.collector.CollectorSupport;
import com.military.intelligence.service.collector.RateLimitedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * real Sentinel-2 scenes via CDSE STAC. Search is live; acquire
 * ledgers scene metadata + a linked evidence row (UNVERIFIED tier — promotion
 * follows the signed path). Scenes are REAL publisher data and are badged
 * accordingly; they are never synthetic demo rows.
 */
@RestController
@RequestMapping("/api/v1/intelligence/stac")
public class StacController {

    private static final Logger log = LoggerFactory.getLogger(StacController.class);

    private final InvestigationRepository investigations;
    private final EvidenceRepository evidence;
    private final StacSceneRepository scenes;
    private final CdseStacService stac;
    private final ObjectMapper mapper = new ObjectMapper();

    public StacController(InvestigationRepository investigations, EvidenceRepository evidence,
                          StacSceneRepository scenes, CdseStacService stac) {
        this.investigations = investigations;
        this.evidence = evidence;
        this.scenes = scenes;
        this.stac = stac;
    }

    private UUID invId(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        UUID iid = UUID.fromString(String.valueOf(v));
        if (!investigations.existsById(iid)) throw new IllegalArgumentException("investigation not found");
        return iid;
    }

    private static double[] bbox(Object v) {
        if (v == null) throw new IllegalArgumentException("bbox [west,south,east,north] required");
        String s = String.valueOf(v);
        String[] parts = s.split(",");
        if (parts.length != 4) throw new IllegalArgumentException("bbox [west,south,east,north] required");
        double[] out = new double[4];
        for (int i = 0; i < 4; i++) {
            try {
                out[i] = Double.parseDouble(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bbox must be numeric");
            }
        }
        return out;
    }

    @PostMapping("/search")
    public ResponseEntity<?> search(@RequestBody Map<String, Object> body) {
        try {
            double[] box = bbox(body.get("bbox"));
            String from = body.get("datetimeFrom") == null ? null : String.valueOf(body.get("datetimeFrom"));
            String to = body.get("datetimeTo") == null ? null : String.valueOf(body.get("datetimeTo"));
            Double cloud = body.get("cloudMax") == null ? null : Double.parseDouble(String.valueOf(body.get("cloudMax")));
            int limit = body.get("limit") == null ? 10 : Integer.parseInt(String.valueOf(body.get("limit")));
            CdseStacService.SearchResult r = stac.search(box, from, to, cloud, limit);
            return ResponseEntity.ok(Map.of(
                    "scenes", r.scenes().stream().map(CdseStacService::summary).collect(Collectors.toList()),
                    "filteredOut", r.filteredOut(),
                    "realImagery", true));
        } catch (RateLimitedException ex) {
            return ResponseEntity.status(429).body(Map.of("error", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(502).body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("stac search failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "CDSE STAC unavailable"));
        }
    }

    @PostMapping("/acquire")
    public ResponseEntity<?> acquire(@RequestBody Map<String, Object> body) {
        try {
            UUID iid = invId(body.get("investigationId"));
            StacScene s;
            Object feature = body.get("feature");
            if (feature != null) {
                JsonNode node = mapper.valueToTree(feature);
                s = CdseStacService.normalize(node);
                if (s == null) throw new IllegalArgumentException("feature is not a usable STAC item");
            } else if (body.get("itemId") != null) {
                Object coll = body.get("collection");
                s = stac.getItem(coll == null ? null : String.valueOf(coll), String.valueOf(body.get("itemId")));
            } else {
                throw new IllegalArgumentException("feature (STAC item) or itemId required");
            }
            s.setInvestigationId(iid);
            Optional<StacScene> existing = scenes.findByInvestigationIdAndCollectionAndItemId(iid, s.getCollection(), s.getItemId());
            StacScene row = existing.orElseGet(() -> {
                s.setContentHash(CollectorSupport.sha256(CdseStacService.canonicalBytes(s)));
                return scenes.save(s);
            });
            Evidence e = new Evidence();
            e.setId(UUID.randomUUID());
            e.setInvestigationId(iid);
            e.setSourceType("SATELLITE_SCENE");
            e.setSourceUri(row.getSelfUrl());
            e.setPublisher("ESA Copernicus");
            e.setMime("application/geo+json");
            e.setSha256(row.getContentHash());
            e.setIngestMethod("CDSE_STAC");
            e.setTransformChain("[\"cdse-stac-search\",\"scene-ledger\"]");
            e.setStrength("DIRECT_OBSERVATION");
            e.setSynthetic(false);
            e.setObservedAt(row.getAcquiredAt());
            e.setTimePrecision("exact");
            e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
            e.setAnalystNote("Sentinel-2 L2A " + row.getItemId()
                    + (row.getCloudCover() != null ? (" cloud=" + row.getCloudCover() + "%") : ""));
            evidence.save(e);
            return ResponseEntity.ok(Map.of(
                    "sceneId", row.getId(), "evidenceId", e.getId(),
                    "itemId", row.getItemId(), "realImagery", true));
        } catch (RateLimitedException ex) {
            return ResponseEntity.status(429).body(Map.of("error", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(502).body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            log.error("stac acquire failed", ex);
            return ResponseEntity.status(502).body(Map.of("error", "scene acquire failed"));
        }
    }

    @GetMapping("/scenes")
    public ResponseEntity<?> list(@RequestParam(value = "investigationId", required = false) String inv) {
        try {
            UUID iid = invId(inv);
            List<StacScene> rows = iid == null
                    ? scenes.findAll().stream().limit(100).collect(Collectors.toList())
                    : scenes.findByInvestigationIdOrderByAcquiredAtDesc(iid);
            return ResponseEntity.ok(rows.stream().map(CdseStacService::summary).collect(Collectors.toList()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/scenes/{id}")
    public ResponseEntity<?> detail(@PathVariable("id") UUID id) {
        return scenes.findById(id)
                .map(s -> ResponseEntity.ok(detail(s)))
                .orElse(ResponseEntity.notFound().build());
    }

    private static Map<String, Object> detail(StacScene s) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("collection", s.getCollection());
        m.put("itemId", s.getItemId());
        m.put("acquiredAt", String.valueOf(s.getAcquiredAt()));
        m.put("bbox", String.valueOf(s.getBbox()));
        m.put("geometry", String.valueOf(s.getGeometry()));
        m.put("cloudCover", String.valueOf(s.getCloudCover()));
        m.put("mgrsTile", String.valueOf(s.getMgrsTile()));
        m.put("platform", String.valueOf(s.getPlatform()));
        m.put("visualAsset", String.valueOf(s.getVisualAsset()));
        m.put("thumbnail", String.valueOf(s.getThumbnailAsset()));
        m.put("product", String.valueOf(s.getProductAsset()));
        m.put("tileable", Boolean.TRUE.equals(s.getTileable()));
        m.put("tileableReason", String.valueOf(s.getTileableReason()));
        m.put("contentHash", String.valueOf(s.getContentHash()));
        m.put("realImagery", true);
        return m;
    }
}
