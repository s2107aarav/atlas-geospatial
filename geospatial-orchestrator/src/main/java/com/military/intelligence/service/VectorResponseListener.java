package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.config.RabbitMQConfig;
import com.military.intelligence.domain.SearchResult;
import com.military.intelligence.domain.StatePayload;
import com.military.intelligence.domain.TaskMetric;
import com.military.intelligence.domain.TaskStatus;
import com.military.intelligence.domain.VectorResponsePayload;
import com.military.intelligence.repository.TacticalTerrainRepository;
import com.military.intelligence.repository.TaskMetricRepository;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class VectorResponseListener {

    private static final Logger log = LoggerFactory.getLogger(VectorResponseListener.class);
    private static final String OFFICIAL_PRITHVI_MODEL = "ibm-nasa-geospatial/Prithvi-EO-1.0-100M";
    private static final String OFFICIAL_PRITHVI_REVISION = "f3a9ea7a1723621b0aeceb4de993093704d712c5";
    private static final String OFFICIAL_PRITHVI_BANDS = "B02,B03,B04,B8A,B11,B12";
    /** Phase 3: pinned 2.0-TL triple. Either triple passes; anything else is refused. */
    private static final String PRITHVI_V2_MODEL = "ibm-nasa-geospatial/Prithvi-EO-2.0-100M-TL";
    private static final String PRITHVI_V2_REVISION = "2c84e383194986040f883cc43d7869002c425e1b";
    private static final String PRITHVI_V2_BANDS = "B02,B03,B04,B8A,B11,B12";
    private static final int PRITHVI_EMBEDDING_DIMENSION = 768;
    @org.springframework.beans.factory.annotation.Autowired
    private RlsService rls;

    private final TacticalTerrainRepository repository;
    private final SseRegistry sseRegistry;
    private final StateManager stateManager;
    private final TaskMetricRepository metricRepository;
    private final ObjectMapper objectMapper;
    private final com.military.intelligence.repository.EvidenceRepository evidenceRepository;
    private final com.military.intelligence.repository.TransformStepRepository transformRepository;

    @org.springframework.beans.factory.annotation.Autowired
    public VectorResponseListener(TacticalTerrainRepository repository,
                                  SseRegistry sseRegistry,
                                  StateManager stateManager,
                                  TaskMetricRepository metricRepository,
                                  ObjectMapper objectMapper,
                                  com.military.intelligence.repository.EvidenceRepository evidenceRepository,
                                  com.military.intelligence.repository.TransformStepRepository transformRepository) {
        this.repository = repository;
        this.sseRegistry = sseRegistry;
        this.stateManager = stateManager;
        this.metricRepository = metricRepository;
        this.objectMapper = objectMapper;
        this.evidenceRepository = evidenceRepository;
        this.transformRepository = transformRepository;
    }

    /** Back-compat for tests wiring fewer args. */
    public VectorResponseListener(TacticalTerrainRepository repository,
                                  SseRegistry sseRegistry,
                                  StateManager stateManager,
                                  TaskMetricRepository metricRepository,
                                  ObjectMapper objectMapper,
                                  com.military.intelligence.repository.EvidenceRepository evidenceRepository) {
        this(repository, sseRegistry, stateManager, metricRepository, objectMapper, evidenceRepository, null);
    }

    /** Back-compat for tests wiring fewer args. */
    public VectorResponseListener(TacticalTerrainRepository repository,
                                  SseRegistry sseRegistry,
                                  StateManager stateManager,
                                  TaskMetricRepository metricRepository,
                                  ObjectMapper objectMapper) {
        this(repository, sseRegistry, stateManager, metricRepository, objectMapper, null, null);
    }

    /** Pinned triples only: 1.0-100M or 2.0-100M-TL. Mixed triples (v2 model
     * with 1.0 bands, wrong revision, …) are refused — cosine must never run
     * across embedding spaces. */
    static boolean isPinnedModelTriple(String modelId, String revision, String bands) {
        if (OFFICIAL_PRITHVI_MODEL.equals(modelId)
                && OFFICIAL_PRITHVI_REVISION.equals(revision)
                && OFFICIAL_PRITHVI_BANDS.equals(bands)) {
            return true;
        }
        return PRITHVI_V2_MODEL.equals(modelId)
                && PRITHVI_V2_REVISION.equals(revision)
                && PRITHVI_V2_BANDS.equals(bands);
    }

    @RabbitListener(queues = RabbitMQConfig.RESPONSE_QUEUE, ackMode = "MANUAL")
    public void receiveVectorMessage(Message message, Channel channel) throws IOException {
        VectorResponsePayload payload = objectMapper.readValue(message.getBody(), VectorResponsePayload.class);
        receiveVector(payload, channel, message);
    }

    public void receiveVector(VectorResponsePayload payload, Channel channel, Message message) throws IOException {
        try {
            log.info("Received vector completion event for Task ID: {} with Model: {}",
                payload.getTaskId(), payload.getModelId());

            if (!isPinnedModelTriple(payload.getModelId(), payload.getModelRevision(), payload.getBandConfiguration())
                    || !Boolean.TRUE.equals(payload.getIsPretrained())
                    || payload.getModelVersion() == null || payload.getModelRevision() == null
                    || payload.getBandConfiguration() == null || payload.getEmbeddingDim() == null
                    || payload.getEmbeddingDim() != PRITHVI_EMBEDDING_DIMENSION
                    || payload.getVector() == null || payload.getVector().size() != payload.getEmbeddingDim()) {
                throw new IllegalArgumentException(
                    "Embedding response is not a verified 768-dimensional pinned Prithvi vector with complete provenance"
                );
            }

            // Emit HNSW Graph routing step
            sseRegistry.sendEvent(payload.getTaskId(), java.util.Map.of(
                "taskId", payload.getTaskId().toString(),
                "status", "HNSW_GREEDY_SEARCH",
                "name", "HNSW Greedy Search Graph Routing",
                "desc", "Traversing O(log N) vector graph using pgvector cosine distance"
            ));

            // Format vector to string "[0.1, 0.2, ...]" for pgvector CAST
            String vectorString = "[" + payload.getVector().stream()
                    .map(String::valueOf)
                    .collect(Collectors.joining(",")) + "]";

            // Get search filters (re-validate: Redis is unauthenticated, never trust blindly).
            // Fail-closed: a missing state (unknown task or state-store outage) must
            // never degrade into a default-filter search — ghost messages die loudly.
            StatePayload currentState = stateManager.getState(payload.getTaskId());
            if (currentState == null) {
                throw new IllegalStateException(
                    "task state unavailable for " + payload.getTaskId()
                    + " (unknown task or state store down); refusing default-filter search");
            }
            java.util.Map<String, Object> filters = currentState.getSearchFilters();
            int topK = 5;
            double threshold = 0.0;
            String terrainClass = null;
            String searchMode = "HYBRID";
            double vitWeight = 0.70;
            double ndviWeight = 0.15;
            double ndwiWeight = 0.10;
            double brightnessWeight = 0.05;
            Double minLat = null;
            Double maxLat = null;
            Double minLon = null;
            Double maxLon = null;
            String excludeFilename = null;

            if (filters != null) {
                try {
                    if (filters.containsKey("topK")) { topK = Integer.parseInt(filters.get("topK").toString()); }
                    if (filters.containsKey("threshold")) { threshold = Double.parseDouble(filters.get("threshold").toString()); }
                    if (filters.containsKey("terrainClass")) { terrainClass = (String) filters.get("terrainClass"); }
                    if (filters.containsKey("searchMode")) { searchMode = (String) filters.get("searchMode"); }
                    if (filters.containsKey("vitWeight")) { vitWeight = Double.parseDouble(filters.get("vitWeight").toString()); }
                    if (filters.containsKey("ndviWeight")) { ndviWeight = Double.parseDouble(filters.get("ndviWeight").toString()); }
                    if (filters.containsKey("brightnessWeight")) { brightnessWeight = Double.parseDouble(filters.get("brightnessWeight").toString()); }
                    if (filters.containsKey("ndwiWeight")) { ndwiWeight = Double.parseDouble(filters.get("ndwiWeight").toString()); }
                    if (filters.containsKey("minLat")) { minLat = Double.parseDouble(filters.get("minLat").toString()); }
                    if (filters.containsKey("maxLat")) { maxLat = Double.parseDouble(filters.get("maxLat").toString()); }
                    if (filters.containsKey("minLon")) { minLon = Double.parseDouble(filters.get("minLon").toString()); }
                    if (filters.containsKey("maxLon")) { maxLon = Double.parseDouble(filters.get("maxLon").toString()); }
                    if (filters.containsKey("excludeFilename")) { excludeFilename = (String) filters.get("excludeFilename"); }
                } catch (Exception parseEx) {
                    throw new IllegalArgumentException("Stored search filters are corrupt");
                }
                // Clamp to upload-time contract
                if (topK < 1 || topK > 20) topK = 5;
                if (!Double.isFinite(threshold) || threshold < 0.0 || threshold > 1.0) threshold = 0.0;
                if ((searchMode == null || !java.util.Set.of("PRITHVI_ONLY", "VIT_ONLY", "SPECTRAL_ONLY", "HYBRID").contains(searchMode))) searchMode = "HYBRID";
                for (double w : new double[]{vitWeight, ndviWeight, ndwiWeight, brightnessWeight}) {
                    if (!Double.isFinite(w) || w < 0 || w > 10) { vitWeight = 0.70; ndviWeight = 0.15; ndwiWeight = 0.10; brightnessWeight = 0.05; break; }
                }
                if (minLat != null && (!Double.isFinite(minLat) || minLat < -90 || minLat > 90)) minLat = null;
                if (maxLat != null && (!Double.isFinite(maxLat) || maxLat < -90 || maxLat > 90)) maxLat = null;
                if (minLon != null && (!Double.isFinite(minLon) || minLon < -180 || minLon > 180)) minLon = null;
                if (maxLon != null && (!Double.isFinite(maxLon) || maxLon < -180 || maxLon > 180)) maxLon = null;
                if (minLat != null && maxLat != null && minLat > maxLat) { minLat = null; maxLat = null; }
                if (minLon != null && maxLon != null && minLon > maxLon) { minLon = null; maxLon = null; }
                if (terrainClass != null && terrainClass.length() > 64) terrainClass = null;
                if (excludeFilename != null && excludeFilename.length() > 512) excludeFilename = null;
            }

            long dbSearchStart = System.currentTimeMillis();

            // Search PostgreSQL pgvector with model filtering
            List<Object[]> rows = repository.findNearestNeighborsNative(
                    vectorString, topK, threshold, terrainClass, searchMode,
                    payload.getNdvi(), payload.getNdwi(), payload.getBrightness(),
                    vitWeight, ndviWeight, ndwiWeight, brightnessWeight,
                    minLat, maxLat, minLon, maxLon,
                    payload.getModelId(), payload.getModelVersion(), payload.getModelRevision(),
                    payload.getEmbeddingDim(), payload.getBandConfiguration(), excludeFilename);

            long dbSearchEnd = System.currentTimeMillis();

            // Emit Cosine Similarity step
            sseRegistry.sendEvent(payload.getTaskId(), java.util.Map.of(
                "taskId", payload.getTaskId().toString(),
                "status", "COSINE_SIMILARITY",
                "name", "PostgreSQL Vector Cosine Distance",
                "desc", "Computing exact spatial cosine similarity with L2-normalized Prithvi embeddings"
            ));

            List<SearchResult> results = new ArrayList<>();
            for (Object[] row : rows) {
                if (row == null || row.length < 12 || row[0] == null
                        || java.util.stream.IntStream.of(1, 2, 3, 5, 6, 7, 8, 9, 10, 11)
                            .anyMatch(i -> !(row[i] instanceof Number)
                                    || !Double.isFinite(((Number) row[i]).doubleValue()))) {
                    log.warn("Ignoring incomplete vector search row for task {}", payload.getTaskId());
                    continue;
                }
                String filename = (String) row[0];
                double lat = ((Number) row[1]).doubleValue();
                double lon = ((Number) row[2]).doubleValue();
                double vitScore = ((Number) row[3]).doubleValue();
                String tClass = (String) row[4];
                float ndvi = ((Number) row[5]).floatValue();
                float ndwi = ((Number) row[6]).floatValue();
                float brightness = ((Number) row[7]).floatValue();
                double ndviScore = ((Number) row[8]).doubleValue();
                double ndwiScore = ((Number) row[9]).doubleValue();
                double brightnessScore = ((Number) row[10]).doubleValue();
                double hybridScore = ((Number) row[11]).doubleValue();

                double displayScore = hybridScore;
                if ("VIT_ONLY".equals(searchMode) || "PRITHVI_ONLY".equals(searchMode)) displayScore = vitScore;

                String explanation = generateExplanation(searchMode, vitScore, ndviScore, ndwiScore, brightnessScore);

                SearchResult searchResult = new SearchResult(filename, lat, lon, displayScore, tClass, ndvi, ndwi, brightness,
                                             vitScore, ndviScore, ndwiScore, brightnessScore, hybridScore, explanation);

                // Parse precomputed target polygon directly from database column (13th column)
                if (row.length > 12 && row[12] != null) {
                    String targetPolygonStr = (String) row[12];
                    if (!targetPolygonStr.trim().isEmpty()) {
                        try {
                            List<List<Double>> targetPolygon = objectMapper.readValue(
                                targetPolygonStr,
                                new com.fasterxml.jackson.core.type.TypeReference<List<List<Double>>>() {}
                            );
                            searchResult.setTargetPolygon(targetPolygon);
                        } catch (Exception e) {
                            log.error("Failed to parse target polygon JSON for filename: {}", filename, e);
                        }
                    }
                }

                if (row.length > 13 && row[13] != null) {
                    searchResult.setEmbeddingModel((String) row[13]);
                }
                if (row.length > 14 && row[14] != null) {
                    searchResult.setModelVersion((String) row[14]);
                }
                // 19th column: georef quality. Synthetic demo rows must never render as positions.
                if (row.length > 18 && row[18] != null) {
                    searchResult.setGeorefQuality((String) row[18]);
                }

                results.add(searchResult);
            }

            long completedAt = System.currentTimeMillis();

            // Query telemetry statistics for explainability panel
            Map<String, Object> queryStats = new HashMap<>();
            queryStats.put("queryNdvi", payload.getNdvi());
            queryStats.put("queryNdwi", payload.getNdwi());
            queryStats.put("queryBrightness", payload.getBrightness());
            queryStats.put("searchMode", searchMode);
            queryStats.put("spectralSignature", payload.getSpectralSignature());
            queryStats.put("candidateStrategy", "semantic-300+spectral-300");
            queryStats.put("vitWeight", vitWeight);
            queryStats.put("ndviWeight", ndviWeight);
            queryStats.put("ndwiWeight", ndwiWeight);
            queryStats.put("brightnessWeight", brightnessWeight);
            queryStats.put("topK", topK);
            queryStats.put("threshold", threshold);
            queryStats.put("totalResults", results.size());
            queryStats.put("hasHeatmap", Boolean.TRUE.equals(payload.getHasHeatmap()));
            queryStats.put("modelId", payload.getModelId());
            queryStats.put("modelVersion", payload.getModelVersion());
            queryStats.put("modelClass", payload.getModelClass());
            queryStats.put("modelRevision", payload.getModelRevision());
            queryStats.put("bandConfiguration", payload.getBandConfiguration());
            queryStats.put("isPretrained", Boolean.TRUE.equals(payload.getIsPretrained()));
            queryStats.put("embeddingDim", payload.getEmbeddingDim());

            // Compute Task Timings
            if (payload.getDispatchedAt() != null && payload.getEmbeddingCompletedAt() != null) {
                TaskMetric metric = new TaskMetric();
                metric.setTaskId(payload.getTaskId());
                metric.setDispatchedAt(payload.getDispatchedAt());
                metric.setEmbeddingCompletedAt(payload.getEmbeddingCompletedAt());
                metric.setDbSearchStartedAt(dbSearchStart);
                metric.setCompletedAt(completedAt);

                long embeddingTime = payload.getEmbeddingCompletedAt() - payload.getDispatchedAt();
                long dbSearchTime = dbSearchEnd - dbSearchStart;
                long totalTime = completedAt - payload.getDispatchedAt();
                long queueTime = dbSearchStart - payload.getEmbeddingCompletedAt();

                metric.setEmbeddingTimeMs(embeddingTime);
                metric.setDbSearchTimeMs(dbSearchTime);
                metric.setTotalTimeMs(totalTime);
                metric.setQueueTimeMs(queueTime);

                metricRepository.save(metric);

                queryStats.put("taskMetrics", metric);
            }

            // Save results to Redis state manager
            stateManager.updateState(payload.getTaskId(), new StatePayload(TaskStatus.COMPLETED, results, null, queryStats, filters));

            // ledger the retrieval run as derived evidence (best-effort).
            // EuroSAT display coordinates are synthetic: retain quarantine and
            // persist explicitly under the training role, including the flush.
            try {
                if (evidenceRepository != null && !results.isEmpty()) {
                    SearchResult top = results.get(0);
                    com.military.intelligence.domain.Evidence ev =
                            new com.military.intelligence.domain.Evidence();
                    ev.setId(java.util.UUID.randomUUID());
                    ev.setSourceType("SATELLITE_RETRIEVAL");
                    ev.setSourceUri("retrieval:" + payload.getTaskId());
                    ev.setIngestMethod("PIPELINE");
                    ev.setStrength("DERIVED_MODEL_OUTPUT");
                    ev.setProvenanceClass("SYNTHETIC");
                    ev.setModelId(payload.getModelId());
                    ev.setModelRevision(payload.getModelRevision());
                    ev.setTransformChain(objectMapper.writeValueAsString(java.util.Map.of(
                            "embedding", payload.getModelId() + "@" + payload.getModelRevision()
                                    + " bands=" + payload.getBandConfiguration(),
                            "top_hit", top.getFilename() + " score=" + top.getSimilarityScore(),
                            "n_results", results.size(),
                            "search_mode", searchMode)));
                    ev.setSynthetic(true);
                    ev.setAnalystNote("Candidate pool is synthetic-geo EuroSAT; re-resolve against sourced STAC before assessment");
                    ev.setTaskId(payload.getTaskId());
                    ev.setCollectedAt(new java.sql.Timestamp(System.currentTimeMillis()));
                    ev.setTimePrecision("unknown");
                    rls.asTraining(() -> evidenceRepository.saveAndFlush(ev));
                }
            } catch (Exception ledgerEx) {
                log.warn("Retrieval evidence ledger failed for task {}", payload.getTaskId(), ledgerEx);
            }

            // Stream completion to frontend
            Map<String, Object> finalPayload = new HashMap<>();
            finalPayload.put("taskId", payload.getTaskId().toString());
            finalPayload.put("status", "COMPLETED");
            finalPayload.put("results", results);
            finalPayload.put("queryStats", queryStats);

            sseRegistry.sendEvent(payload.getTaskId(), finalPayload);

            // persist the backend-observed derivation chain.
            ledgerTransforms(payload, filters, searchMode, topK, threshold, results);

            log.info("Successfully finished search and streamed {} results for Task ID: {}", results.size(), payload.getTaskId());

            channel.basicAck(message.getMessageProperties().getDeliveryTag(), false);

        } catch (Exception e) {
            log.error("Fatal error processing vector response for task: {}", payload != null ? payload.getTaskId() : "unknown", e);
            try {
                if (payload != null && payload.getTaskId() != null) {
                    stateManager.updateState(payload.getTaskId(), new StatePayload(TaskStatus.FAILED, null, "Search failed", null, null));
                    sseRegistry.sendEvent(payload.getTaskId(), java.util.Map.of("taskId", payload.getTaskId().toString(), "status", "ERROR", "error", "Search failed"));
                }
            } catch (Exception ignored) {}
            channel.basicNack(message.getMessageProperties().getDeliveryTag(), false, false);
        }
    }

    private void ledgerTransforms(VectorResponsePayload payload, java.util.Map<String, Object> filters,
                                   String searchMode, int topK, double threshold,
                                   List<SearchResult> results) {
        if (transformRepository == null) return;
        try {
            String inputHash = null;
            try {
                if (evidenceRepository != null) {
                    var src = evidenceRepository.findByTaskId(payload.getTaskId());
                    if (src != null) {
                        for (var e : src) {
                            if ("SATELLITE_OPTICAL".equals(e.getSourceType())
                                    || "SATELLITE_ARCHIVE".equals(e.getSourceType())) {
                                inputHash = e.getSha256();
                                break;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            String top = results.isEmpty() ? "none"
                    : results.get(0).getFilename() + " score=" + results.get(0).getSimilarityScore();
            String outputHash = shaHex(top);
            step(payload, "INGEST", "spring-upload",
                    "mode=" + searchMode + " topK=" + topK + " threshold=" + threshold, inputHash, null);
            step(payload, "PREPROCESS", "prithvi-adapter",
                    "bands=" + payload.getBandConfiguration() + " version=" + payload.getModelVersion()
                    + " norm=" + orUnknown(payload.getNormalization()),
                    inputHash, null);
            step(payload, "INFER",
                    String.valueOf(payload.getModelId()) + "@" + String.valueOf(payload.getModelRevision()),
                    "dim=" + payload.getEmbeddingDim() + " pretrained=" + payload.getIsPretrained()
                    + " pool=" + orUnknown(payload.getPooling())
                    + " device=" + orUnknown(payload.getDevice()),
                    inputHash, null);
            step(payload, "SEARCH", "pgvector-HNSW-cosine",
                    "mode=" + searchMode + " hits=" + results.size(), inputHash, outputHash);
        } catch (Exception e) {
            log.debug("transform ledger skipped: {}", e.getMessage());
        }
    }

    private void step(VectorResponsePayload payload, String name, String tool,
                      String params, String inHash, String outHash) {
        com.military.intelligence.domain.TransformStep t =
                new com.military.intelligence.domain.TransformStep();
        t.setId(java.util.UUID.randomUUID());
        t.setTaskId(payload.getTaskId());
        t.setStep(name);
        t.setTool(tool);
        t.setParams(params);
        t.setInputHash(inHash);
        t.setOutputHash(outHash);
        t.setCreatedAt(new java.sql.Timestamp(System.currentTimeMillis()));
        transformRepository.save(t);
    }

    private static String orUnknown(String s) {
        return (s == null || s.isBlank()) ? "unknown (pre-E3 worker)" : s;
    }

    private static String shaHex(String s) {        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private String generateExplanation(String searchMode, double vit, double ndvi, double ndwi, double bright) {        if ("VIT_ONLY".equals(searchMode) || "PRITHVI_ONLY".equals(searchMode)) {
            return String.format("Match driven purely by Prithvi foundation model deep semantic spatial embedding (Cosine similarity: %.1f%%).", vit * 100);
        } else if ("SPECTRAL_ONLY".equals(searchMode)) {
            return String.format("Match driven strictly by physical spectral features: Vegetation Match=%.1f%%, Moisture Match=%.1f%%, Albedo Match=%.1f%%.",
                    ndvi * 100, ndwi * 100, bright * 100);
        } else {
            return String.format("Hybrid Match: Prithvi Semantic=%.1f%%, NDVI (Veg)=%.1f%%, NDWI (Water)=%.1f%%, Albedo=%.1f%%. Multi-modal synthesis.",
                    vit * 100, ndvi * 100, ndwi * 100, bright * 100);
        }
    }
}
