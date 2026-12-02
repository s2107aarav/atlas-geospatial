package com.military.intelligence.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.StatePayload;
import com.military.intelligence.service.SseRegistry;
import com.military.intelligence.service.StateManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class IntelligenceControllerTest {

    @TempDir
    Path tempDir;

    private IntelligenceController controller;
    private StateManager stateManager;
    private RabbitTemplate rabbitTemplate;
    private SseRegistry sseRegistry;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        stateManager = Mockito.mock(StateManager.class);
        Mockito.when(stateManager.reserveTask(Mockito.any())).thenReturn(true);
        rabbitTemplate = Mockito.mock(RabbitTemplate.class);
        sseRegistry = Mockito.mock(SseRegistry.class);
        objectMapper = new ObjectMapper();
        controller = new IntelligenceController(rabbitTemplate, stateManager, sseRegistry, objectMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "uploadDir", tempDir.toString());
    }

    @Test
    void testHybridWeightNormalization() {
        byte[] validTiffHeader = new byte[] { 0x49, 0x49, 0x2A, 0x00, 0x00 };
        MockMultipartFile nonEmptyFile = new MockMultipartFile("file", "test.tif", "image/tiff", validTiffHeader);

        ResponseEntity<?> response = controller.uploadImage(
                nonEmptyFile, null, 5, 0.0, null, "HYBRID", 1.0, 0.5, 0.3, 0.2, null, null, null, null, null, null
        );
        assertEquals(202, response.getStatusCode().value());

        ArgumentCaptor<StatePayload> stateCaptor = ArgumentCaptor.forClass(StatePayload.class);
        Mockito.verify(stateManager, Mockito.atLeastOnce()).updateState(Mockito.any(UUID.class), stateCaptor.capture());

        Map<String, Object> filters = stateCaptor.getValue().getSearchFilters();
        assertEquals(0.5, (double) filters.get("vitWeight"), 0.001);
        assertEquals(0.25, (double) filters.get("ndviWeight"), 0.001);
        assertEquals(0.15, (double) filters.get("ndwiWeight"), 0.001);
        assertEquals(0.10, (double) filters.get("brightnessWeight"), 0.001);
        assertTrue(filters.containsKey("queuedAt"));
    }

    @Test
    void testSpectralWeightNormalization() {
        byte[] validTiffHeader = new byte[] { 0x49, 0x49, 0x2A, 0x00, 0x00 };
        MockMultipartFile file = new MockMultipartFile("file", "test.tif", "image/tiff", validTiffHeader);

        ResponseEntity<?> response = controller.uploadImage(
                file, null, 5, 0.0, null, "SPECTRAL_ONLY", 1.0, 0.3, 0.1, 0.1, null, null, null, null, null, null
        );

        assertEquals(202, response.getStatusCode().value());
        ArgumentCaptor<StatePayload> stateCaptor = ArgumentCaptor.forClass(StatePayload.class);
        Mockito.verify(stateManager, Mockito.atLeastOnce()).updateState(Mockito.any(UUID.class), stateCaptor.capture());

        Map<String, Object> filters = stateCaptor.getValue().getSearchFilters();
        assertEquals(1.0, (double) filters.get("vitWeight"), 0.001);
        assertEquals(0.6, (double) filters.get("ndviWeight"), 0.001);
        assertEquals(0.2, (double) filters.get("ndwiWeight"), 0.001);
        assertEquals(0.2, (double) filters.get("brightnessWeight"), 0.001);
    }

    @Test
    void testUploadRejectsEmptyFile() {
        MockMultipartFile emptyFile = new MockMultipartFile("file", "test.tif", "image/tiff", new byte[0]);
        ResponseEntity<?> response = controller.uploadImage(
                emptyFile, null, 5, 0.0, null, "HYBRID", 0.7, 0.15, 0.1, 0.05, null, null, null, null, null, null
        );
        assertEquals(400, response.getStatusCode().value());
    }

    @Test
    void testUploadRejectsInvalidMagicBytes() {
        byte[] fakeBytes = new byte[] { 0x12, 0x34, 0x56, 0x78 };
        MockMultipartFile invalidFile = new MockMultipartFile("file", "test.txt", "text/plain", fakeBytes);
        ResponseEntity<?> response = controller.uploadImage(
                invalidFile, null, 5, 0.0, null, "HYBRID", 0.7, 0.15, 0.1, 0.05, null, null, null, null, null, null
        );
        assertEquals(400, response.getStatusCode().value());
    }

    @Test
    void testUploadRejectsInvalidBounds() {
        byte[] validTiffHeader = new byte[] { 0x49, 0x49, 0x2A, 0x00, 0x00 };
        MockMultipartFile file = new MockMultipartFile("file", "test.tif", "image/tiff", validTiffHeader);

        // minLat > maxLat
        ResponseEntity<?> response = controller.uploadImage(
                file, null, 5, 0.0, null, "HYBRID", 0.7, 0.15, 0.1, 0.05, 50.0, 40.0, 10.0, 20.0, null, null
        );
        assertEquals(400, response.getStatusCode().value());
    }

    @Test
    void testNlpSearchWordBoundaryAndGeocoding() {
        // Heuristic path directly: hermetic regardless of any live NLP service on :5001.
        // Test European query (Germany)
        Map<String, String> req1 = Map.of("query", "Locate rivers near Rhine in Germany");
        ResponseEntity<?> resp1 = controller.heuristicNlpSearch(req1.get("query"), req1);
        assertEquals(200, resp1.getStatusCode().value());
        @SuppressWarnings("unchecked")
        Map<String, Object> body1 = (Map<String, Object>) resp1.getBody();
        assertEquals("River", body1.get("terrainClass"));
        assertEquals("Germany", body1.get("locationName"));
        assertTrue((Boolean) body1.get("isCoveredByDataset"));
        assertNotNull(body1.get("minLat"));
        @SuppressWarnings("unchecked")
        Map<String, Object> entities1 = (Map<String, Object>) body1.get("entities");
        assertEquals("river", String.valueOf(entities1.get("terrainSpan")).toLowerCase());
        assertEquals("germany", String.valueOf(entities1.get("locationSpan")).toLowerCase());

        // Test outside-Europe query (India)
        Map<String, String> req2 = Map.of("query", "Find industrial sites in India");
        ResponseEntity<?> resp2 = controller.heuristicNlpSearch(req2.get("query"), req2);
        assertEquals(200, resp2.getStatusCode().value());
        @SuppressWarnings("unchecked")
        Map<String, Object> body2 = (Map<String, Object>) resp2.getBody();
        assertEquals("Industrial", body2.get("terrainClass"));
        assertEquals("India", body2.get("locationName"));
        assertFalse((Boolean) body2.get("isCoveredByDataset"));
        assertNotNull(body2.get("coverageNotice"));
    }

    @Test
    void eurosatCatalogListsAndFiltersAllClassScenes() throws Exception {
        ReflectionTestUtils.setField(controller, "dataDir", tempDir.toString());
        String[] classes = { "AnnualCrop", "Forest", "HerbaceousVegetation", "Highway", "Industrial",
                "Pasture", "PermanentCrop", "Residential", "River", "SeaLake" };
        for (String category : classes) {
            Path classDir = tempDir.resolve("eurosat/EuroSAT_MS").resolve(category);
            Files.createDirectories(classDir);
            Files.write(classDir.resolve(category + "_1.tif"), new byte[] { 1 });
        }

        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>)
                controller.listEuroSatScenes("forest_1", "", 8, 0);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(1, response.getBody().get("total"));
        assertEquals("Forest", ((java.util.List<IntelligenceController.EuroSatScene>) response.getBody().get("results")).get(0).category());
    }

    @Test
    void eurosatCatalogBoundsPageSize() {
        assertEquals(400, controller.listEuroSatScenes("", "", 51, 0).getStatusCode().value());
    }

    @Test
    void testUploadLedgersSourceEvidence() {
        var evidenceRepository =
                Mockito.mock(com.military.intelligence.repository.EvidenceRepository.class);
        var withLedger = new IntelligenceController(
                rabbitTemplate, stateManager, sseRegistry, objectMapper, null, evidenceRepository, null);
        byte[] validTiffHeader = new byte[] { 0x49, 0x49, 0x2A, 0x00, 0x00 };
        MockMultipartFile file = new MockMultipartFile("file", "ledger.tif", "image/tiff", validTiffHeader);

        ResponseEntity<?> response = withLedger.uploadImage(
                file, null, 5, 0.0, null, "HYBRID", 0.7, 0.15, 0.1, 0.05,
                null, null, null, null, null, null);
        assertEquals(202, response.getStatusCode().value());

        ArgumentCaptor<com.military.intelligence.domain.Evidence> captor =
                ArgumentCaptor.forClass(com.military.intelligence.domain.Evidence.class);
        Mockito.verify(evidenceRepository).save(captor.capture());
        com.military.intelligence.domain.Evidence ev = captor.getValue();
        assertEquals("SATELLITE_OPTICAL", ev.getSourceType());
        assertEquals("UPLOAD", ev.getIngestMethod());
        assertEquals("DIRECT_OBSERVATION", ev.getStrength());
        assertFalse(ev.getSynthetic());
        assertNotNull(ev.getTaskId());
    }

    @Test
    void uploadAndNlpSearchEnforceRateLimitViaRateLimitServiceWithoutSpoofingXff() {
        var req = Mockito.mock(jakarta.servlet.http.HttpServletRequest.class);
        Mockito.when(req.getRemoteAddr()).thenReturn("10.10.0.5");
        Mockito.when(req.getHeader("X-Forwarded-For")).thenReturn("203.0.113.1");

        byte[] validTiffHeader = new byte[] { 0x49, 0x49, 0x2A, 0x00, 0x00 };
        MockMultipartFile file = new MockMultipartFile("file", "rate.tif", "image/tiff", validTiffHeader);

        for (int i = 0; i < 20; i++) {
            ResponseEntity<?> ok = controller.uploadImage(
                    file, null, 5, 0.0, null, "HYBRID", 0.7, 0.15, 0.1, 0.05,
                    null, null, null, null, null, req);
            assertEquals(202, ok.getStatusCode().value());
        }
        ResponseEntity<?> limitedUpload = controller.uploadImage(
                file, null, 5, 0.0, null, "HYBRID", 0.7, 0.15, 0.1, 0.05,
                null, null, null, null, null, req);
        assertEquals(429, limitedUpload.getStatusCode().value());
        assertEquals(com.military.intelligence.service.RateLimitService.limited(), limitedUpload.getBody());

        // Even if X-Forwarded-For rotates, nlp-search is keyed on remoteAddr by default (TRUST_PROXY unset).
        for (int i = 0; i < 20; i++) {
            Mockito.when(req.getHeader("X-Forwarded-For")).thenReturn("198.51.100." + i);
            ResponseEntity<?> ok = controller.nlpSearch(Map.of("query", "Find rivers in Germany"), req);
            assertEquals(200, ok.getStatusCode().value());
        }
        ResponseEntity<?> limitedNlp = controller.nlpSearch(Map.of("query", "Find rivers in Germany"), req);
        assertEquals(429, limitedNlp.getStatusCode().value());
        assertEquals(com.military.intelligence.service.RateLimitService.limited(), limitedNlp.getBody());
    }

    @Test
    @SuppressWarnings("unchecked")
    void heuristicNlpTelemetryAndSpectralReflectCanonicalHlsBands() {
        ResponseEntity<?> sysResp = controller.heuristicNlpSearch("system diagnostic status", Map.of());
        assertEquals(200, sysResp.getStatusCode().value());
        Map<String, Object> sys = (Map<String, Object>) sysResp.getBody();
        assertEquals("SYSTEM_TELEMETRY", sys.get("intent"));
        assertFalse(String.valueOf(sys.get("title")).contains("OVERLORD"));
        assertFalse(String.valueOf(sys.get("hardwareDevice")).contains("Apple Silicon MPS"));
        assertNull(sys.get("databaseIndexedVectors"));
        assertEquals("unavailable", sys.get("telemetrySource"));
        String channels = String.valueOf(sys.get("spectralChannels"));
        assertTrue(channels.contains("B8A") && channels.contains("B11") && channels.contains("B12"));
        assertFalse(channels.contains("B05") || channels.contains("B06") || channels.contains("B07"));

        ResponseEntity<?> specResp = controller.heuristicNlpSearch("explain spectral bands ndvi", Map.of());
        assertEquals(200, specResp.getStatusCode().value());
        Map<String, Object> spec = (Map<String, Object>) specResp.getBody();
        String insight = String.valueOf(spec.get("spectralInsight"));
        assertTrue(insight.contains("B8A") && insight.contains("B11") && insight.contains("B12"));
        assertFalse(insight.contains("B05-B07") || insight.contains("(B08"));
    }

    @Test
    void blocklistConfigurationFailsClosed() {
        for (String raw : java.util.List.of("x", "1,2,3", "4,1,2,3", "NaN,1,2,3", "-91,0,1,2", "0,1,2,3;")) {
            assertThrows(IllegalArgumentException.class, () -> IntelligenceController.parseBlockedAreas(raw), raw);
        }
        assertEquals(1, IntelligenceController.parseBlockedAreas("-1,1,-2,2").size());
    }

    @Test
    void streamRejectsUnknownTasks() {
        var ex = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.streamStatus(UUID.randomUUID()));
        assertEquals(404, ex.getStatusCode().value());
        Mockito.verifyNoInteractions(sseRegistry);
    }
}
