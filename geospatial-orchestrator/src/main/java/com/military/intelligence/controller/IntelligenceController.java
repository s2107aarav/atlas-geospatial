package com.military.intelligence.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.config.RabbitMQConfig;
import com.military.intelligence.domain.IngestionPayload;
import com.military.intelligence.domain.StatePayload;
import com.military.intelligence.domain.TaskStatus;
import com.military.intelligence.service.RateLimitService;
import com.military.intelligence.service.SseRegistry;
import com.military.intelligence.service.StateManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.beans.factory.annotation.Value;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/v1/intelligence")
public class IntelligenceController {
    private static final List<String> EUROSAT_CLASSES = List.of(
            "AnnualCrop", "Forest", "HerbaceousVegetation", "Highway", "Industrial",
            "Pasture", "PermanentCrop", "Residential", "River", "SeaLake");

    public record EuroSatScene(String category, String filename) {}

    private volatile List<EuroSatScene> euroSatSceneCatalog;

    private final java.net.http.HttpClient nlpHttp = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofMillis(1500)).build();

    @PersistenceContext
    private EntityManager entityManager;

    private static final Logger log = LoggerFactory.getLogger(IntelligenceController.class);

    private final RabbitTemplate rabbitTemplate;
    private final StateManager stateManager;
    private final SseRegistry sseRegistry;
    private final ObjectMapper objectMapper;
    private final com.military.intelligence.repository.TacticalTerrainRepository tacticalTerrainRepository;
    private final com.military.intelligence.repository.EvidenceRepository evidenceRepository;
    private final com.military.intelligence.repository.TransformStepRepository transformRepository;
    private final RateLimitService rateLimitService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.military.intelligence.service.LlmCopilotService llmCopilotService;

    @Value("${app.upload.dir:/tmp/geo_ingest/}")
    private String uploadDir = "/tmp/geo_ingest/";

    @Value("${app.data.dir:./data}")
    private String dataDir = "./data";

    @org.springframework.beans.factory.annotation.Autowired
    public IntelligenceController(RabbitTemplate rabbitTemplate, StateManager stateManager, SseRegistry sseRegistry, ObjectMapper objectMapper, com.military.intelligence.repository.TacticalTerrainRepository tacticalTerrainRepository, com.military.intelligence.repository.EvidenceRepository evidenceRepository, com.military.intelligence.repository.TransformStepRepository transformRepository, RateLimitService rateLimitService) {
        this.rabbitTemplate = rabbitTemplate;
        this.stateManager = stateManager;
        this.sseRegistry = sseRegistry;
        this.objectMapper = objectMapper;
        this.tacticalTerrainRepository = tacticalTerrainRepository;
        this.evidenceRepository = evidenceRepository;
        this.transformRepository = transformRepository;
        this.rateLimitService = rateLimitService != null ? rateLimitService : new RateLimitService(null);
    }

    public IntelligenceController(RabbitTemplate rabbitTemplate, StateManager stateManager, SseRegistry sseRegistry, ObjectMapper objectMapper, com.military.intelligence.repository.TacticalTerrainRepository tacticalTerrainRepository, com.military.intelligence.repository.EvidenceRepository evidenceRepository, com.military.intelligence.repository.TransformStepRepository transformRepository) {
        this(rabbitTemplate, stateManager, sseRegistry, objectMapper, tacticalTerrainRepository, evidenceRepository, transformRepository, new RateLimitService(null));
    }

    public IntelligenceController(RabbitTemplate rabbitTemplate, StateManager stateManager, SseRegistry sseRegistry, ObjectMapper objectMapper) {
        this(rabbitTemplate, stateManager, sseRegistry, objectMapper, null, null, null, new RateLimitService(null));
    }

    @Value("${BLOCKLIST_BBOXES:}")
    private String blocklistBboxes = "";
    private List<double[]> blockedAreas = List.of();

    @PostConstruct
    public void init() {
        blockedAreas = parseBlockedAreas(blocklistBboxes);
        new File(uploadDir).mkdirs();
    }

    static List<double[]> parseBlockedAreas(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<double[]> areas = new java.util.ArrayList<>();
        for (String box : raw.split(";", -1)) {
            String[] parts = box.split(",", -1);
            if (parts.length != 4) throw new IllegalArgumentException("BLOCKLIST_BBOXES requires four coordinates per area");
            double[] v = java.util.Arrays.stream(parts).map(String::trim).mapToDouble(Double::parseDouble).toArray();
            if (java.util.Arrays.stream(v).anyMatch(n -> !Double.isFinite(n))
                    || v[0] < -90 || v[1] > 90 || v[2] < -180 || v[3] > 180
                    || v[0] > v[1] || v[2] > v[3]) {
                throw new IllegalArgumentException("Invalid BLOCKLIST_BBOXES coordinates");
            }
            areas.add(v);
        }
        return List.copyOf(areas);
    }

    @PostMapping("/upload")
    public ResponseEntity<?> uploadImage(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "taskId", required = false) String taskIdStr,
            @RequestParam(value = "topK", defaultValue = "5") int topK,
            @RequestParam(value = "threshold", defaultValue = "0.0") double threshold,
            @RequestParam(value = "terrainClass", required = false) String terrainClass,
            @RequestParam(value = "searchMode", defaultValue = "HYBRID") String searchMode,
            @RequestParam(value = "vitWeight", defaultValue = "0.70") double vitWeight,
            @RequestParam(value = "ndviWeight", defaultValue = "0.15") double ndviWeight,
            @RequestParam(value = "ndwiWeight", defaultValue = "0.10") double ndwiWeight,
            @RequestParam(value = "brightnessWeight", defaultValue = "0.05") double brightnessWeight,
            @RequestParam(value = "minLat", required = false) Double minLat,
            @RequestParam(value = "maxLat", required = false) Double maxLat,
            @RequestParam(value = "minLon", required = false) Double minLon,
            @RequestParam(value = "maxLon", required = false) Double maxLon,
            @RequestParam(value = "excludeFilename", required = false) String excludeFilename,
            HttpServletRequest request) {
        try {
            if (!rateLimitService.allow("intelligence:upload:" + RateLimitService.clientIp(request), 20, Duration.ofMinutes(1)).allowed()) {
                return ResponseEntity.status(429).body(RateLimitService.limited());
            }
            if (file.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("error", "File is empty"));
            }
            if (topK < 1 || topK > 20 || !Double.isFinite(threshold) || threshold < 0.0 || threshold > 1.0
                    || !Double.isFinite(vitWeight) || !Double.isFinite(ndviWeight)
                    || !Double.isFinite(ndwiWeight) || !Double.isFinite(brightnessWeight)
                    || vitWeight < 0 || ndviWeight < 0 || ndwiWeight < 0 || brightnessWeight < 0) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid search parameters"));
            }
            if ((minLat != null && (!Double.isFinite(minLat) || minLat < -90 || minLat > 90))
                    || (maxLat != null && (!Double.isFinite(maxLat) || maxLat < -90 || maxLat > 90))
                    || (minLon != null && (!Double.isFinite(minLon) || minLon < -180 || minLon > 180))
                    || (maxLon != null && (!Double.isFinite(maxLon) || maxLon < -180 || maxLon > 180))) {
                return ResponseEntity.badRequest().body(Map.of("error", "Geographic bounds must be finite and in range"));
            }
            if ((minLat != null && maxLat != null && minLat > maxLat)
                    || (minLon != null && maxLon != null && minLon > maxLon)) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid geographic bounds"));
            }
            // blocklist bboxes (ETHICS.md). Env BLOCKLIST_BBOXES="minLat,maxLat,minLon,maxLon;..."
            if (isBlocked(minLat, maxLat, minLon, maxLon)) {
                return ResponseEntity.status(451).body(Map.of("error", "Area blocked by policy"));
            }
            if (searchMode == null || !java.util.Set.of("PRITHVI_ONLY", "VIT_ONLY", "SPECTRAL_ONLY", "HYBRID").contains(searchMode)) {
                return ResponseEntity.badRequest().body(Map.of("error", "Unsupported search mode"));
            }

            // Normalize weights
            if ("HYBRID".equals(searchMode)) {
                double total = vitWeight + ndviWeight + ndwiWeight + brightnessWeight;
                if (total > 0) {
                    vitWeight /= total;
                    ndviWeight /= total;
                    ndwiWeight /= total;
                    brightnessWeight /= total;
                } else {
                    return ResponseEntity.badRequest().body(Map.of("error", "Hybrid weights must sum to more than zero"));
                }
            } else if ("SPECTRAL_ONLY".equals(searchMode)) {
                double total = ndviWeight + ndwiWeight + brightnessWeight;
                if (total > 0) {
                    ndviWeight /= total;
                    ndwiWeight /= total;
                    brightnessWeight /= total;
                } else {
                    return ResponseEntity.badRequest().body(Map.of("error", "Spectral weights must sum to more than zero"));
                }
            }


            // Secure Magic Bytes Validation
            byte[] header = new byte[4];
            try (java.io.InputStream is = file.getInputStream()) {
                int bytesRead = is.read(header, 0, 4);
                if (bytesRead < 4) {
                    return ResponseEntity.badRequest().body(Map.of("error", "File is too small to be a valid image"));
                }
            }
            boolean isTiffI = (header[0] == (byte) 0x49 && header[1] == (byte) 0x49 && header[2] == (byte) 0x2A && header[3] == (byte) 0x00);
            boolean isTiffM = (header[0] == (byte) 0x4D && header[1] == (byte) 0x4D && header[2] == (byte) 0x00 && header[3] == (byte) 0x2A);
            boolean isZip = (header[0] == (byte) 0x50 && header[1] == (byte) 0x4B && header[2] == (byte) 0x03 && header[3] == (byte) 0x04);
            if (!isTiffI && !isTiffM && !isZip) {
                return ResponseEntity.badRequest().body(Map.of("error", "Only multispectral TIFF or ZIP (for time-series) uploads are supported by the Prithvi pipeline."));
            }

            // If ZIP, validate entries against directory traversal and verify non-empty
            // also cap uncompressed bytes (1GiB) to block ZIP bombs.
            if (isZip) {
                try (ZipInputStream zis = new ZipInputStream(file.getInputStream())) {
                    ZipEntry entry;
                    int tifCount = 0;
                    int totalEntries = 0;
                    long totalUncompressed = 0;
                    byte[] buf = new byte[8192];
                    while ((entry = zis.getNextEntry()) != null) {
                        totalEntries++;
                        if (totalEntries > 50) {
                            return ResponseEntity.badRequest().body(Map.of("error", "ZIP archive exceeds limit of 50 files."));
                        }
                        String name = entry.getName();
                        if (name.contains("..") || name.startsWith("/") || name.startsWith("\\")
                                || name.contains(":") || name.toLowerCase().contains("%2e")) {
                            return ResponseEntity.badRequest().body(Map.of("error", "ZIP archive contains an unsafe path: " + name));
                        }
                        if (name.toLowerCase().endsWith(".tif") || name.toLowerCase().endsWith(".tiff")) {
                            tifCount++;
                        }
                        int n;
                        while ((n = zis.read(buf)) != -1) {
                            totalUncompressed += n;
                            if (totalUncompressed > 1024L * 1024L * 1024L) {
                                return ResponseEntity.badRequest().body(Map.of("error", "ZIP uncompressed size exceeds 1GiB"));
                            }
                        }
                        zis.closeEntry();
                    }
                    if (tifCount == 0) {
                        return ResponseEntity.badRequest().body(Map.of("error", "ZIP archive must contain at least one .tif or .tiff file."));
                    }
                }
            }

            // Generate UUID and path (allowlist extensions only)
            UUID taskId = (taskIdStr != null && !taskIdStr.trim().isEmpty()) ? UUID.fromString(taskIdStr) : UUID.randomUUID();
            String originalFilename = file.getOriginalFilename();
            String extension = (originalFilename != null && originalFilename.contains(".")) ? originalFilename.substring(originalFilename.lastIndexOf(".")).toLowerCase() : ".tiff";
            if (!extension.equals(".tif") && !extension.equals(".tiff") && !extension.equals(".zip")) {
                return ResponseEntity.badRequest().body(Map.of("error", "Only .tif/.tiff/.zip uploads are supported"));
            }
            String newFilename = taskId + extension;
            Path uploadBase = Paths.get(uploadDir).toAbsolutePath().normalize();
            Files.createDirectories(uploadBase);
            Path destination = uploadBase.resolve(newFilename).normalize();
            if (!destination.startsWith(uploadBase)) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid upload destination"));
            }

            for (String suffix : List.of(".tif", ".tiff", ".zip", "_query.png")) {
                if (Files.exists(uploadBase.resolve(taskId + suffix))) {
                    return ResponseEntity.status(409).body(Map.of("error", "Task ID already exists"));
                }
            }
            try {
                Files.createFile(uploadBase.resolve(taskId + ".claim"));
            } catch (java.nio.file.FileAlreadyExistsException ex) {
                return ResponseEntity.status(409).body(Map.of("error", "Task ID already exists"));
            }
            if (!stateManager.reserveTask(taskId)) {
                return ResponseEntity.status(409).body(Map.of("error", "Task ID already exists"));
            }
            try (var input = file.getInputStream();
                 var output = Files.newOutputStream(destination, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                input.transferTo(output);
            }

            // ledger the upload as source evidence (best-effort, never fails the upload).
            // Raw user bytes are real observations, hence synthetic=false; seeded demo rows
            // are written synthetic=true by the demo seeder, never here.
            try {
                if (evidenceRepository != null) {
                    com.military.intelligence.domain.Evidence ev =
                            new com.military.intelligence.domain.Evidence();
                    ev.setId(UUID.randomUUID());
                    ev.setSourceType(extension.equals(".zip") ? "SATELLITE_ARCHIVE" : "SATELLITE_OPTICAL");
                    ev.setSourceUri(originalFilename);
                    ev.setMime(file.getContentType());
                    ev.setIngestMethod("UPLOAD");
                    ev.setTransformChain("[\"upload:" + newFilename + "\"]");
                    ev.setStrength("DIRECT_OBSERVATION");
                    ev.setSynthetic(false);
                    ev.setTaskId(taskId);
                    ev.setSha256(sha256Of(destination));
                    ev.setCollectedAt(new java.sql.Timestamp(System.currentTimeMillis()));
                    ev.setTimePrecision("unknown");
                    evidenceRepository.save(ev);
                }
            } catch (Exception ledgerEx) {
                log.debug("evidence ledger insert skipped: {}", ledgerEx.getMessage());
            }

            java.util.Map<String, Object> filters = new java.util.HashMap<>();
            filters.put("topK", topK);
            filters.put("threshold", threshold);
            filters.put("searchMode", searchMode);
            filters.put("vitWeight", vitWeight);
            filters.put("ndviWeight", ndviWeight);
            filters.put("ndwiWeight", ndwiWeight);
            filters.put("brightnessWeight", brightnessWeight);
            filters.put("queuedAt", System.currentTimeMillis());
            if (terrainClass != null && !terrainClass.isEmpty()) {
                filters.put("terrainClass", terrainClass);
            }
            if (minLat != null) filters.put("minLat", minLat);
            if (maxLat != null) filters.put("maxLat", maxLat);
            if (minLon != null) filters.put("minLon", minLon);
            if (maxLon != null) filters.put("maxLon", maxLon);
            if (excludeFilename != null && !excludeFilename.isBlank()) filters.put("excludeFilename", excludeFilename);

            // Update State to QUEUED
            StatePayload initialState = new StatePayload(TaskStatus.QUEUED, null, null, null, filters);
            stateManager.updateState(taskId, initialState);

            // Publish to RabbitMQ (ghost-task fix: rollback Redis + delete file on failure)
            IngestionPayload payload = new IngestionPayload(taskId, destination.toString());
            String jsonPayload = objectMapper.writeValueAsString(payload);
            try {
                rabbitTemplate.convertAndSend(RabbitMQConfig.EXCHANGE, "ai.extract", jsonPayload);
            } catch (Exception publishEx) {
                log.error("RabbitMQ publish failed for task {}", taskId, publishEx);
                stateManager.deleteState(taskId);
                try { Files.deleteIfExists(destination); } catch (Exception ignored) {}
                return ResponseEntity.status(503).body(Map.of("error", "Inference queue unavailable, try again"));
            }

            // Update State to PROCESSING
            StatePayload processingState = new StatePayload(TaskStatus.PROCESSING, null, null, null, filters);
            stateManager.updateState(taskId, processingState);

            // Phase 2 audit (best-effort, no PII): mission_audit for replay + accountability
            try {
                entityManager.createNativeQuery(
                        "INSERT INTO mission_audit(task_id, search_mode, top_k, min_lat, max_lat, min_lon, max_lon, terrain_class) "
                        + "VALUES (:tid, :mode, :topk, :minlat, :maxlat, :minlon, :maxlon, :tclass) "
                        + "ON CONFLICT (task_id) DO NOTHING")
                        .setParameter("tid", taskId)
                        .setParameter("mode", searchMode)
                        .setParameter("topk", topK)
                        .setParameter("minlat", minLat)
                        .setParameter("maxlat", maxLat)
                        .setParameter("minlon", minLon)
                        .setParameter("maxlon", maxLon)
                        .setParameter("tclass", terrainClass)
                        .executeUpdate();
            } catch (Exception auditEx) {
                log.debug("mission_audit insert skipped: {}", auditEx.getMessage());
            }

            // Emit AMQP_ROUTING step to UI
            Map<String, String> amqpStep = Map.of(
                "taskId", taskId.toString(),
                "status", "AMQP_ROUTING",
                "name", "AMQP Queue Routing Protocol",
                "desc", "Dispatching raw bytes to High-Speed Event Bus"
            );
            sseRegistry.sendEvent(taskId, amqpStep);

            return ResponseEntity.accepted().body(Map.of("task_id", taskId.toString()));

        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            log.error("Failed to process upload", e);
            return ResponseEntity.internalServerError().body(Map.of("error", "Internal server error processing upload"));
        }
    }

    /** Phase 2: mission replay for shareable ?mission= URLs (time-travel debugger). */
    @GetMapping("/mission/{task_id}")
    public ResponseEntity<?> getMission(@PathVariable("task_id") UUID taskId) {
        StatePayload s = stateManager.getState(taskId);
        if (s == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(s);
    }

    /** Batch 5 (E3-lite): backend-observed derivation chain for a mission. */
    @GetMapping("/mission/{task_id}/transforms")
    public ResponseEntity<?> getTransforms(@PathVariable("task_id") UUID taskId) {
        if (transformRepository == null) {
            return ResponseEntity.ok(java.util.List.of());
        }
        return ResponseEntity.ok(transformRepository.findByTaskIdOrderByCreatedAtAsc(taskId));
    }

    /** Phase 4: evidence pack (md + json + hashes) for chain of custody. No imagery bytes. */
    @GetMapping("/mission/{task_id}/pack")
    public ResponseEntity<?> getMissionPack(@PathVariable("task_id") UUID taskId) {
        StatePayload s = stateManager.getState(taskId);
        if (s == null) return ResponseEntity.notFound().build();
        try {
            String body = objectMapper.writeValueAsString(s);
            String sha;
            try {
                var md = java.security.MessageDigest.getInstance("SHA-256");
                byte[] h = md.digest(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                for (byte b : h) sb.append(String.format("%02x", b));
                sha = sb.toString();
            } catch (Exception ex) { sha = "unavailable"; }
            return ResponseEntity.ok(Map.of(
                    "taskId", taskId.toString(),
                    "exportedAt", System.currentTimeMillis(),
                    "classification", "UNCLASSIFIED // PROPRIETARY GEOINT",
                    "state", s,
                    "sha256", sha,
                    "method", "archive + reverse-search + triangulate + disconfirm before publish"));
        } catch (Exception e) {
            return ResponseEntity.ok(Map.of("taskId", taskId.toString(), "state", s));
        }
    }

    private boolean isBlocked(Double minLat, Double maxLat, Double minLon, Double maxLon) {
        double qMinLat = minLat != null ? minLat : -90, qMaxLat = maxLat != null ? maxLat : 90;
        double qMinLon = minLon != null ? minLon : -180, qMaxLon = maxLon != null ? maxLon : 180;
        return blockedAreas.stream().anyMatch(b -> qMinLat <= b[1] && qMaxLat >= b[0]
                && qMinLon <= b[3] && qMaxLon >= b[2]);
    }

    @GetMapping(value = "/stream/{task_id}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamStatus(@PathVariable("task_id") UUID taskId) {
        StatePayload currentState = stateManager.getState(taskId);
        if (currentState == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Task not found");
        }
        SseEmitter emitter = new SseEmitter(1800000L);
        sseRegistry.register(taskId, emitter);
        try {
            emitter.send(SseEmitter.event().name("status").data(currentState));
        } catch (Exception e) {
            log.warn("Failed to send initial SSE status: {}", e.getMessage());
        }

        return emitter;
    }

    /**
     * Global status stream used by the multi-job frontend dashboard.
     * Task-specific streams remain available above for direct consumers.
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamAllStatuses() {
        SseEmitter emitter = new SseEmitter(1800000L);
        sseRegistry.registerGlobal(emitter);
        return emitter;
    }

    @GetMapping(value = "/image/{category}/{filename}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> getImage(@PathVariable("category") String category, @PathVariable("filename") String filename) {
        try {
            Path basePath = Paths.get(dataDir, "eurosat", "web").toAbsolutePath().normalize();
            Path imagePath = basePath.resolve(Paths.get(category, filename)).toAbsolutePath().normalize();

            if (!imagePath.startsWith(basePath)) {
                return ResponseEntity.badRequest().build();
            }

            if (Files.exists(imagePath)) {
                byte[] imageBytes = Files.readAllBytes(imagePath);
                return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(imageBytes);
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (Exception e) {
            log.error("Failed to fetch image: {}/{}", category, filename, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping(value = "/heatmap/{task_id}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> getHeatmap(@PathVariable("task_id") UUID taskId) {
        try {
            Path uploadBase = Paths.get(uploadDir).toAbsolutePath().normalize();
            Path heatmapPath = uploadBase.resolve(taskId + "_heatmap.png").normalize();
            if (!heatmapPath.startsWith(uploadBase)) {
                return ResponseEntity.badRequest().build();
            }
            if (Files.exists(heatmapPath)) {
                byte[] imageBytes = Files.readAllBytes(heatmapPath);
                return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(imageBytes);
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (Exception e) {
            log.error("Failed to fetch heatmap: {}", taskId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping(value = "/query-image/{task_id}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> getQueryImage(@PathVariable("task_id") UUID taskId) {
        try {
            Path queryImagePath = Paths.get(uploadDir, taskId + "_query.png").toAbsolutePath().normalize();
            Path uploadBase = Paths.get(uploadDir).toAbsolutePath().normalize();
            if (!queryImagePath.startsWith(uploadBase)) return ResponseEntity.badRequest().build();
            if (!Files.exists(queryImagePath)) return ResponseEntity.notFound().build();
            return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(Files.readAllBytes(queryImagePath));
        } catch (Exception e) {
            log.error("Failed to fetch query preview for task {}", taskId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping(value = "/tif/{category}/{filename}", produces = "image/tiff")
    public ResponseEntity<byte[]> getTif(@PathVariable("category") String category, @PathVariable("filename") String filename) {
        try {
            Path basePath = Paths.get(dataDir, "eurosat", "EuroSAT_MS").toAbsolutePath().normalize();
            Path tifPath = basePath.resolve(Paths.get(category, filename)).toAbsolutePath().normalize();

            if (!tifPath.startsWith(basePath)) {
                return ResponseEntity.badRequest().build();
            }

            if (Files.exists(tifPath)) {
                byte[] tifBytes = Files.readAllBytes(tifPath);
                String safeName = filename.replaceAll("[\\r\\n\"]", "_");
                return ResponseEntity.ok()
                        .header("Content-Disposition", "attachment; filename=\"" + safeName + "\"")
                        .body(tifBytes);
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (Exception e) {
            log.error("Failed to fetch TIFF: {}/{}", category, filename, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping("/eurosat/scenes")
    public ResponseEntity<?> listEuroSatScenes(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "8") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        if (q.length() > 100 || limit < 1 || limit > 50 || offset < 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "q must be at most 100 characters, limit 1..50, and offset non-negative"));
        }
        if (!category.isBlank() && !EUROSAT_CLASSES.contains(category)) {
            return ResponseEntity.badRequest().body(Map.of("error", "unknown EuroSAT class"));
        }
        try {
            String needle = q.strip().toLowerCase(Locale.ROOT);
            List<EuroSatScene> matches = getEuroSatSceneCatalog().stream()
                    .filter(scene -> category.isBlank() || scene.category().equals(category))
                    .filter(scene -> needle.isEmpty()
                            || scene.filename().toLowerCase(Locale.ROOT).contains(needle)
                            || scene.category().toLowerCase(Locale.ROOT).contains(needle))
                    .toList();
            int from = Math.min(offset, matches.size());
            int to = Math.min(from + limit, matches.size());
            return ResponseEntity.ok(Map.of(
                    "total", matches.size(),
                    "offset", offset,
                    "limit", limit,
                    "results", matches.subList(from, to)));
        } catch (Exception e) {
            log.error("Failed to list EuroSAT scenes", e);
            return ResponseEntity.internalServerError().body(Map.of("error", "EuroSAT catalog is unavailable"));
        }
    }

    private List<EuroSatScene> getEuroSatSceneCatalog() throws java.io.IOException {
        List<EuroSatScene> cached = euroSatSceneCatalog;
        if (cached != null) return cached;
        synchronized (this) {
            if (euroSatSceneCatalog != null) return euroSatSceneCatalog;
            Path root = Paths.get(dataDir, "eurosat", "EuroSAT_MS").toAbsolutePath().normalize();
            java.util.ArrayList<EuroSatScene> scenes = new java.util.ArrayList<>(27000);
            for (String category : EUROSAT_CLASSES) {
                Path classDir = root.resolve(category).normalize();
                if (!classDir.startsWith(root) || !Files.isDirectory(classDir)) continue;
                try (var files = Files.list(classDir)) {
                    files.filter(Files::isRegularFile)
                            .map(path -> path.getFileName().toString())
                            .filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".tif")
                                    || name.toLowerCase(Locale.ROOT).endsWith(".tiff"))
                            .sorted(Comparator.naturalOrder())
                            .forEach(name -> scenes.add(new EuroSatScene(category, name)));
                }
            }
            euroSatSceneCatalog = List.copyOf(scenes);
            return euroSatSceneCatalog;
        }
    }

    @PostMapping("/nlp-search")
    public ResponseEntity<?> nlpSearch(@RequestBody java.util.Map<String, ?> payload,
                                       HttpServletRequest request) {
        if (payload == null || payload.get("query") == null || payload.get("query").toString().trim().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "A mission directive is required"));
        }
        if (!rateLimitService.allow("intelligence:nlp-search:" + RateLimitService.clientIp(request), 20, Duration.ofMinutes(1)).allowed()) {
            return ResponseEntity.status(429).body(RateLimitService.limited());
        }
        String rawQuery = payload.get("query").toString().trim();
        if (rawQuery.length() > 2000) {
            return ResponseEntity.badRequest().body(Map.of("error", "query too long (max 2000)"));
        }

        // 1. Attempt LLM Qwen 2.5 3B Copilot parse (allowlisted + sanitized inside the service)
        java.util.Map<String, Object> neuralResult = null;
        String parser = null;
        if (llmCopilotService != null) {
            neuralResult = llmCopilotService.parseQuery(rawQuery);
            if (neuralResult != null && !neuralResult.isEmpty()) {
                parser = llmCopilotService.parserId();
            }
        }

        // 2. Fallback to Python Neural NLP Agent parse (MiniLM-L6-v2 + Nominatim OpenStreetMap) if LLM fails
        if (neuralResult == null || neuralResult.isEmpty()) {
            try {
                java.util.Map<String, Object> nlpPayload = new java.util.HashMap<>(payload);
                if (!nlpPayload.containsKey("indexedVectorsCount") && tacticalTerrainRepository != null) {
                    try {
                        nlpPayload.put("indexedVectorsCount", tacticalTerrainRepository.count());
                    } catch (Exception ignored) {
                        // Leave absent so Python worker queries DB or returns honest unknown.
                    }
                }
                String reqJson = objectMapper.writeValueAsString(nlpPayload);
                java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
                        .uri(java.net.URI.create(System.getenv().getOrDefault("NLP_SERVICE_URL", "http://127.0.0.1:5001") + "/api/v1/nlp/parse"))
                        .header("Content-Type", "application/json")
                        .timeout(java.time.Duration.ofSeconds(4))
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(reqJson))
                        .build();

                java.net.http.HttpResponse<String> resp = nlpHttp.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200 && resp.body() != null && !resp.body().isBlank()) {
                    neuralResult = objectMapper.readValue(resp.body(), new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {});
                    parser = "minilm";
                }
            } catch (Exception e) {
                log.debug("Python Neural NLP agent unavailable or timed out: {}", e.getMessage());
            }
        }

        // If Agent succeeded, enrich with database matches and return!
        if (neuralResult != null && !neuralResult.isEmpty()) {
            neuralResult.put("parser", parser != null ? parser : "unknown");
            String terrainClass = neuralResult.get("terrainClass") != null ? neuralResult.get("terrainClass").toString() : null;
            // Defense in depth: the DB lookup key must be allowlisted no matter which parser produced it.
            if (terrainClass != null
                    && !com.military.intelligence.service.LlmCopilotService.TERRAIN_ALLOWLIST.contains(terrainClass)) {
                log.warn("terrainClass off allowlist from {}: {}", parser, terrainClass);
                return heuristicNlpSearch(rawQuery, payload);
            }
            if (tacticalTerrainRepository != null && terrainClass != null) {
                try {
                    java.util.List<com.military.intelligence.domain.TacticalTerrain> previews = tacticalTerrainRepository.findTop10ByTerrainClass(terrainClass);
                    java.util.List<java.util.Map<String, Object>> previewList = new java.util.ArrayList<>();
                    for (com.military.intelligence.domain.TacticalTerrain t : previews) {
                        previewList.add(java.util.Map.of(
                            "filename", t.getFilename(),
                            "previewUrl", "/api/v1/intelligence/image/" + t.getFilename(),
                            "latitude", t.getLatitude(),
                            "longitude", t.getLongitude(),
                            "terrainClass", t.getTerrainClass(),
                            "ndvi", t.getNdvi(),
                            "ndwi", t.getNdwi(),
                            "brightness", t.getBrightness()
                        ));
                        if (previewList.size() >= 4) break;
                    }
                    neuralResult.put("databaseMatches", previewList);
                } catch (Exception e) {
                    log.warn("Failed to fetch database matches: {}", e.getMessage());
                }
            }
            return ResponseEntity.ok(neuralResult);
        }

        return heuristicNlpSearch(rawQuery, payload);
    }

    /** Embedded heuristics: deterministic, no network. Unit-tested directly;
     *  nlpSearch prefers the neural service when reachable (live env may differ). */
    ResponseEntity<?> heuristicNlpSearch(String rawQuery, java.util.Map<String, ?> payload) {
        String query = rawQuery.toLowerCase();

        // Multi-turn context recovery
        String previousClass = payload.get("previousClass") != null ? String.valueOf(payload.get("previousClass")) : null;
        String previousLocation = payload.get("previousLocation") != null ? String.valueOf(payload.get("previousLocation")) : null;
        String previousMode = payload.get("previousMode") != null ? String.valueOf(payload.get("previousMode")) : null;

        java.util.Map<String, Object> params = new java.util.HashMap<>();
        params.put("query", rawQuery);
        params.put("parser", "heuristic");

        // =========================================================================
        // INTENT 1: SYSTEM & HARDWARE TELEMETRY DIAGNOSTIC
        // =========================================================================
        if (matchesWord(query, "system", "status", "health", "telemetry", "diagnostic", "specs", "gpu", "mps", "hardware", "parameters")) {
            Long dbVectorCount = queryLiveVectorCount();
            String vectorLabel = dbVectorCount != null
                    ? String.format(Locale.ROOT, "%,d embeddings", dbVectorCount)
                    : "indexed embeddings (live DB unavailable)";
            params.put("intent", "SYSTEM_TELEMETRY");
            params.put("title", "ATLAS INFRASTRUCTURE & FOUNDATION MODEL DIAGNOSTIC");
            params.put("modelId", "ibm-nasa-geospatial/Prithvi-EO-1.0-100M");
            params.put("modelClass", "Temporal Vision Transformer MAE (12 Transformer Blocks, 12 Heads)");
            params.put("parameterCount", "112,639,488 parameters (112.6M)");
            params.put("embeddingDimension", 768);
            params.put("hardwareDevice", System.getProperty("os.name", "unknown") + " (" + System.getProperty("os.arch", "unknown") + ")");
            params.put("databaseIndexedVectors", dbVectorCount);
            params.put("telemetrySource", dbVectorCount != null ? "live_db" : "unavailable");
            params.put("indexType", "PostgreSQL 16 + pgvector HNSW Graph (vector_cosine_ops)");
            params.put("messageBus", "RabbitMQ 3.13 (geo_exchange, image_ingestion_queue, vector_response_queue)");
            params.put("stateStore", "Redis 7.2 Key-Value Task State Manager");
            params.put("spectralChannels", "B02 (Blue), B03 (Green), B04 (Red), B8A (Narrow NIR), B11 (SWIR1), B12 (SWIR2)");
            params.put("executionPlan", java.util.List.of(
                "Verify NASA-IBM Prithvi 100M neural backbone on local compute runtime",
                "Inspect AMQP message broker queue latency and consumer health",
                "Probe Redis cluster task state synchronization",
                "Confirm pgvector HNSW cosine similarity index integrity across " + vectorLabel
            ));
            params.put("suggestions", java.util.List.of(
                "Scan for river networks in Germany",
                "Explain Sentinel-2 spectral indices",
                "Locate industrial complexes near France"
            ));
            return ResponseEntity.ok(params);
        }

        // =========================================================================
        // INTENT 2: MULTI-SPECTRAL REFLECTANCE & INDEX REASONING
        // =========================================================================
        if (matchesWord(query, "spectral", "spectrum", "bands", "ndvi", "ndwi", "reflectance", "sam", "infrared", "swir", "false color", "channels", "chlorophyll")) {
            params.put("intent", "SPECTRAL_EXPLAIN");
            params.put("title", "MULTISPECTRAL REFLECTANCE & INDEX PHYSICS");
            params.put("spectralInsight", "Sentinel-2 Multi-Spectral Reflectance Characteristics:\n"
                + "• B02 (490nm, Blue) & B03 (560nm, Green): Rayleigh scattering sensitive; high water penetration.\n"
                + "• B04 (665nm, Red): Chlorophyll-a absorption minimum in photosynthesizing vegetation.\n"
                + "• B8A (865nm, Narrow NIR), B11 (1610nm, SWIR1) & B12 (2190nm, SWIR2): Prithvi-EO-1.0 HLS canopy moisture, mineral, and near-infrared reflectance channels.\n"
                + "• Normalized Difference Vegetation Index (NDVI): (B8A - B04) / (B8A + B04) -> Dense canopies yield > 0.6.\n"
                + "• Normalized Difference Water Index (NDWI): (B03 - B8A) / (B03 + B8A) -> Hydrological bodies yield > 0.2.\n"
                + "• Spectral Angle Mapper (SAM): Computes n-dimensional radian angle between reference vector and observed spectral curve.");
            params.put("executionPlan", java.util.List.of(
                "Acquire calibrated Level-2A surface reflectance spectrum",
                "Compute vegetation (NDVI) and moisture (NDWI) ratio indices",
                "Generate false-color composite raster (Natural RGB, CIR, SWIR)",
                "Calculate Spectral Angle Mapper (SAM) deviation against tactical targets"
            ));
            params.put("suggestions", java.util.List.of(
                "Find forests in Germany with NDVI > 0.5",
                "Scan for rivers in France",
                "System diagnostic check"
            ));
            return ResponseEntity.ok(params);
        }

        // =========================================================================
        // INTENT 3: ORBITAL SEARCH & GEOSPATIAL TARGETING
        // =========================================================================

        // 1. Terrain classification extraction with word boundaries
        String terrainClass = null;
        if (matchesWord(query, "river", "rivers", "stream", "streams", "waterway", "waterways", "canal", "canals")) {
            terrainClass = "River";
        } else if (matchesWord(query, "lake", "lakes", "sea", "seas", "ocean", "oceans", "reservoir", "sealake", "water", "waterbody", "waterbodies")) {
            terrainClass = "SeaLake";
        } else if (matchesWord(query, "forest", "forests", "tree", "trees", "woodland", "woodlands", "jungle", "canopy")) {
            terrainClass = "Forest";
        } else if (matchesWord(query, "highway", "highways", "road", "roads", "motorway", "autobahn", "freeway", "interstate")) {
            terrainClass = "Highway";
        } else if (matchesWord(query, "industrial", "factory", "factories", "plant", "plants", "refinery", "manufacturing", "warehouse", "depot")) {
            terrainClass = "Industrial";
        } else if (matchesWord(query, "residential", "city", "cities", "urban", "town", "housing", "suburb", "building", "buildings", "metropolis")) {
            terrainClass = "Residential";
        } else if (matchesWord(query, "crop", "crops", "annualcrop", "farm", "farms", "agriculture", "field", "fields", "harvest", "farmland")) {
            terrainClass = "AnnualCrop";
        } else if (matchesWord(query, "pasture", "pastures", "grass", "meadow", "meadows", "grazing", "prairie")) {
            terrainClass = "Pasture";
        } else if (matchesWord(query, "vegetation", "herbaceous", "shrub", "shrubs", "heath", "brush")) {
            terrainClass = "HerbaceousVegetation";
        } else if (matchesWord(query, "orchard", "orchards", "vineyard", "vineyards", "permanentcrop", "plantation")) {
            terrainClass = "PermanentCrop";
        }

        // Inherit previous terrain class if refinement query (e.g. "now only with threshold 90%")
        if (terrainClass == null && previousClass != null && !previousClass.isBlank()) {
            terrainClass = previousClass;
        }

        // 2. Comprehensive Geographic Gazetteer Geocoding
        String locationName = null;
        Double minLat = null, maxLat = null, minLon = null, maxLon = null;
        boolean isCoveredByDataset = true;
        String coverageNotice = null;

        if (matchesWord(query, "germany", "berlin", "munich", "frankfurt", "hamburg", "bavaria", "rhine", "ruhr", "cologne", "stuttgart")) {
            locationName = "Germany";
            minLat = 47.0; maxLat = 55.0; minLon = 5.8; maxLon = 15.1;
        } else if (matchesWord(query, "france", "paris", "marseille", "lyon", "bordeaux", "toulouse", "seine", "rhone", "normandy")) {
            locationName = "France";
            minLat = 41.3; maxLat = 51.1; minLon = -5.1; maxLon = 9.6;
        } else if (matchesWord(query, "uk", "united kingdom", "britain", "london", "manchester", "england", "scotland", "wales", "thames")) {
            locationName = "United Kingdom";
            minLat = 49.8; maxLat = 59.4; minLon = -8.7; maxLon = 1.8;
        } else if (matchesWord(query, "italy", "rome", "milan", "naples", "florence", "venice", "po", "sicily", "turin")) {
            locationName = "Italy";
            minLat = 36.6; maxLat = 47.1; minLon = 6.6; maxLon = 18.5;
        } else if (matchesWord(query, "spain", "madrid", "barcelona", "valencia", "seville", "andalusia", "tagus", "ebro")) {
            locationName = "Spain";
            minLat = 36.0; maxLat = 43.8; minLon = -9.3; maxLon = 3.3;
        } else if (matchesWord(query, "netherlands", "holland", "amsterdam", "rotterdam", "hague", "utrecht")) {
            locationName = "Netherlands";
            minLat = 50.7; maxLat = 53.6; minLon = 3.3; maxLon = 7.2;
        } else if (matchesWord(query, "switzerland", "swiss", "geneva", "zurich", "bern", "basel")) {
            locationName = "Switzerland";
            minLat = 45.8; maxLat = 47.8; minLon = 5.9; maxLon = 10.5;
        } else if (matchesWord(query, "austria", "vienna", "salzburg", "tyrol", "innsbruck", "danube")) {
            locationName = "Austria";
            minLat = 46.3; maxLat = 49.1; minLon = 9.5; maxLon = 17.2;
        } else if (matchesWord(query, "poland", "warsaw", "krakow", "gdansk", "vistula", "wroclaw")) {
            locationName = "Poland";
            minLat = 49.0; maxLat = 54.9; minLon = 14.1; maxLon = 24.2;
        } else if (matchesWord(query, "belgium", "brussels", "antwerp", "ghent", "liege")) {
            locationName = "Belgium";
            minLat = 49.5; maxLat = 51.5; minLon = 2.5; maxLon = 6.4;
        } else if (matchesWord(query, "portugal", "lisbon", "porto", "algarve")) {
            locationName = "Portugal";
            minLat = 36.9; maxLat = 42.2; minLon = -9.5; maxLon = -6.2;
        } else if (matchesWord(query, "greece", "athens", "thessaloniki", "aegean", "crete")) {
            locationName = "Greece";
            minLat = 34.8; maxLat = 41.8; minLon = 19.3; maxLon = 28.3;
        } else if (matchesWord(query, "sweden", "stockholm", "gothenburg", "malmo", "scandinavia")) {
            locationName = "Sweden";
            minLat = 55.3; maxLat = 69.1; minLon = 11.0; maxLon = 24.2;
        } else if (matchesWord(query, "norway", "oslo", "bergen", "trondheim", "fjords")) {
            locationName = "Norway";
            minLat = 57.9; maxLat = 71.2; minLon = 4.5; maxLon = 31.1;
        } else if (matchesWord(query, "alps", "alpine")) {
            locationName = "Alps Region";
            minLat = 45.0; maxLat = 48.0; minLon = 5.5; maxLon = 16.0;
        } else if (matchesWord(query, "india", "delhi", "mumbai", "ganges", "himalaya", "bangalore", "kolkata", "chennai")) {
            locationName = "India";
            minLat = 8.0; maxLat = 37.0; minLon = 68.0; maxLon = 97.0;
            isCoveredByDataset = false;
            coverageNotice = "Geographic Target (India: 8°-37°N, 68°-97°E) is outside the European Sentinel-2 baseline coverage (35°-70°N, -12° to 35°E). Executing global multi-spectral spectral matching to locate closest hydrological/terrestrial analogs in active index.";
        } else if (matchesWord(query, "usa", "america", "united states", "us", "california", "texas", "florida", "new york")) {
            locationName = "United States";
            minLat = 24.0; maxLat = 49.0; minLon = -125.0; maxLon = -66.0;
            isCoveredByDataset = false;
            coverageNotice = "Geographic Target (USA) is outside the European Sentinel-2 baseline coverage. Executing global spectral matching across the active tile catalog.";
        }

        // Inherit previous location if refinement
        if (locationName == null && previousLocation != null && !previousLocation.isBlank()) {
            locationName = previousLocation;
        }

        // 3. Mission controls: mode, threshold, and top-K quantity parsing
        String searchMode = "HYBRID";
        if (matchesWord(query, "prithvi", "embedding", "semantic", "visual", "deep")) searchMode = "PRITHVI_ONLY";
        if (query.contains("spectral only") || query.contains("spectral search") || query.contains("physical")) searchMode = "SPECTRAL_ONLY";
        if (query.contains("hybrid") || query.contains("combined") || query.contains("multi-modal")) searchMode = "HYBRID";
        else if (previousMode != null && !previousMode.isBlank()) searchMode = previousMode;

        int topK = 5;
        java.util.regex.Matcher topKMatcher = Pattern.compile("\\b(?:top|best|return|show|limit|count)\\s*-?\\s*(\\d{1,2})\\b").matcher(query);
        if (topKMatcher.find()) topK = Math.max(1, Math.min(20, Integer.parseInt(topKMatcher.group(1))));
        else if (matchesWord(query, "single", "one", "best")) topK = 1;

        double threshold = 0.0;
        java.util.regex.Matcher thresholdMatcher = Pattern.compile("\\b(?:threshold|confidence|similarity|cutoff)\\s*(?:of|at|=)?\\s*(0?\\.\\d+|1(?:\\.0+)?|\\d{1,3})%?\\b").matcher(query);
        if (thresholdMatcher.find()) {
            double parsed = Double.parseDouble(thresholdMatcher.group(1));
            threshold = parsed > 1.0 ? parsed / 100.0 : parsed;
            threshold = Math.max(0.0, Math.min(1.0, threshold));
        }

        params.put("terrainClass", terrainClass);
        params.put("locationName", locationName);
        params.put("isCoveredByDataset", isCoveredByDataset);
        params.put("coverageNotice", coverageNotice);
        params.put("intent", terrainClass == null ? "CLARIFICATION_REQUIRED" : "ORBITAL_SEARCH");
        // Heuristic keyword match strength — a ranking score, never analytic
        // confidence. The key is named matchScore; legacy "confidence" readers
        // must treat it as similarity only (see AgentChat label).
        params.put("matchScore", terrainClass == null ? 0.0 : (locationName == null ? 0.88 : 0.97));
        params.put("confidence", params.get("matchScore")); // back-compat alias, same meaning
        params.put("topK", topK);
        params.put("threshold", threshold);
        params.put("searchMode", searchMode);

        java.util.Map<String, Object> entities = new java.util.HashMap<>();
        entities.put("terrain", terrainClass);
        entities.put("location", locationName);
        entities.put("mode", searchMode);
        entities.put("topK", topK);
        entities.put("threshold", threshold);
        // keep the matched span so a value traces to the query text that produced it.
        // Null span = alias match (e.g. "uk" -> "United Kingdom"); recorded honestly as alias.
        entities.put("terrainSpan", spanOf(rawQuery, terrainClass));
        entities.put("locationSpan", spanOf(rawQuery, locationName));
        params.put("entities", entities);

        Long liveVectors = queryLiveVectorCount();
        String vectorSpan = liveVectors != null
                ? String.format(Locale.ROOT, "%,d vectors", liveVectors)
                : "indexed vectors";
        params.put("executionPlan", java.util.List.of(
            "Synthesize mission entities: Terrain=" + (terrainClass != null ? terrainClass : "Unspecified") + ", Region=" + (locationName != null ? locationName : "Global Index"),
            "Acquire Sentinel-2 multispectral reference frame (B02, B03, B04, B8A, B11, B12)",
            "Run 12-layer Vision Transformer forward pass for 768-D Prithvi embedding",
            "Traverse pgvector HNSW index across " + vectorSpan + " with spatial/spectral constraints",
            "Synthesize multi-modal rankings and stream telemetry to MapLibre GIS HUD"
        ));

        params.put("suggestions", terrainClass == null
            ? java.util.List.of("Find river networks in Germany", "Scan for forests in France", "Show top 10 industrial areas")
            : java.util.List.of("Filter to threshold 90%", "Switch to Prithvi semantic mode", "Limit to top 10 matches", "Explain spectral profile"));

        if (isCoveredByDataset && minLat != null) {
            params.put("minLat", minLat);
            params.put("maxLat", maxLat);
            params.put("minLon", minLon);
            params.put("maxLon", maxLon);
            params.put("bounds", java.util.List.of(minLat, maxLat, minLon, maxLon));
        }

        // Direct Catalog Previews from TacticalTerrainRepository
        if (tacticalTerrainRepository != null && terrainClass != null) {
            try {
                java.util.List<com.military.intelligence.domain.TacticalTerrain> previews = tacticalTerrainRepository.findTop10ByTerrainClass(terrainClass);
                java.util.List<java.util.Map<String, Object>> previewList = new java.util.ArrayList<>();
                for (com.military.intelligence.domain.TacticalTerrain t : previews) {
                    previewList.add(java.util.Map.of(
                        "filename", t.getFilename(),
                        "previewUrl", "/api/v1/intelligence/image/" + t.getFilename(),
                        "latitude", t.getLatitude(),
                        "longitude", t.getLongitude(),
                        "terrainClass", t.getTerrainClass(),
                        "ndvi", t.getNdvi(),
                        "ndwi", t.getNdwi(),
                        "brightness", t.getBrightness()
                    ));
                    if (previewList.size() >= 4) break;
                }
                params.put("databaseMatches", previewList);
            } catch (Exception e) {
                log.warn("Failed to fetch direct previews: {}", e.getMessage());
            }
        }

        return ResponseEntity.ok(params);
    }

    private static String spanOf(String rawQuery, String canonical) {
        if (rawQuery == null || canonical == null) return null;
        // Try camel-case split ("HerbaceousVegetation" -> "herbaceous vegetation") then literal match.
        String spaced = canonical.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile(java.util.regex.Pattern.quote(spaced), java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(rawQuery);
        if (m.find()) return m.group();
        // Singular root ("rivers" query contains "river").
        String root = spaced.endsWith("s") ? spaced.substring(0, spaced.length() - 1) : spaced;
        java.util.regex.Matcher m2 = java.util.regex.Pattern
                .compile("\\b" + java.util.regex.Pattern.quote(root) + "\\w*\\b",
                        java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(rawQuery);
        return m2.find() ? m2.group() : null;
    }

    private static String sha256Of(Path p) {
        try (var in = Files.newInputStream(p);
             var dis = new java.security.DigestInputStream(in,
                     java.security.MessageDigest.getInstance("SHA-256"))) {
            byte[] buf = new byte[8192];
            while (dis.read(buf) != -1) { }
            byte[] h = dis.getMessageDigest().digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private Long queryLiveVectorCount() {
        if (tacticalTerrainRepository == null) {
            return null;
        }
        try {
            return tacticalTerrainRepository.count();
        } catch (Exception e) {
            log.debug("Unable to read live tactical_terrain row count: {}", e.getMessage());
            return null;
        }
    }

    private static boolean matchesWord(String text, String... words) {        for (String word : words) {
            Pattern pattern = Pattern.compile("\\b" + Pattern.quote(word) + "\\b", Pattern.CASE_INSENSITIVE);
            if (pattern.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }
}
