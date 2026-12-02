package com.military.intelligence.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.StacScene;
import com.military.intelligence.service.collector.RateLimitedException;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CdseStacServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Compact but real-shaped Sentinel-2 L2A feature (field layout verified live 2026-09-06). */
    static final String FEATURE = "{"
            + "\"id\":\"S2A_MSIL2A_20240609T102031_N0510_R065_T33UVU_20240609T163346\","
            + "\"bbox\":[13.5,52.25,14.88,53.24],"
            + "\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[[13.5,52.25],[14.88,52.25],[14.88,53.24],[13.5,53.24],[13.5,52.25]]]},"
            + "\"properties\":{\"datetime\":\"2024-06-09T10:20:31.024000Z\",\"eo:cloud_cover\":10.78,"
            + "\"grid:code\":\"MGRS-33UVU\",\"platform\":\"sentinel-2a\"},"
            + "\"assets\":{\"TCI_10m\":{\"href\":\"s3://eodata/TCI.jp2\"},"
            + "\"thumbnail\":{\"href\":\"https://example.com/thumb.jpg\"},"
            + "\"Product\":{\"href\":\"https://example.com/product.zip\"}},"
            + "\"links\":[{\"rel\":\"self\",\"href\":\"https://stac.dataspace.copernicus.eu/v1/x\"}]}";

    static final String FEATURE_CLOUDY = "{"
            + "\"id\":\"S2B_MSIL2A_20240604T101559_N0510_R065_T33UVU_20240604T121234\","
            + "\"bbox\":[13.5,52.25,14.88,53.24],"
            + "\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[]},"
            + "\"properties\":{\"datetime\":\"2024-06-04T10:15:59.000000Z\",\"eo:cloud_cover\":82.4,"
            + "\"grid:code\":\"MGRS-33UVU\",\"platform\":\"sentinel-2b\"},"
            + "\"assets\":{},\"links\":[]}";

    private static JsonNode node(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static CdseStacService stub(String body, AtomicInteger calls, RuntimeException fail, int failTimes) {
        return new CdseStacService(CdseStacService.DEFAULT_BASE, HttpClient.newHttpClient()) {
            @Override
            protected String fetchJson(String url) {
                calls.incrementAndGet();
                if (calls.get() <= failTimes) throw fail;
                return body;
            }
        };
    }

    @Test
    void normalizeRealFeature() {
        StacScene s = CdseStacService.normalize(node(FEATURE));
        assertNotNull(s);
        assertEquals("S2A_MSIL2A_20240609T102031_N0510_R065_T33UVU_20240609T163346", s.getItemId());
        assertEquals("sentinel-2-l2a", s.getCollection());
        assertNotNull(s.getAcquiredAt());
        assertEquals("exact", s.getTimePrecision());
        assertTrue(s.getBbox().contains("13.5"));
        assertTrue(s.getGeometry().contains("Polygon"));
        assertEquals(10.78f, s.getCloudCover(), 0.001);
        assertEquals("MGRS-33UVU", s.getMgrsTile());
        assertEquals("sentinel-2a", s.getPlatform());
        assertEquals("s3://eodata/TCI.jp2", s.getVisualAsset());
        assertEquals("https://example.com/thumb.jpg", s.getThumbnailAsset());
        assertEquals("https://example.com/product.zip", s.getProductAsset());
        assertEquals("https://stac.dataspace.copernicus.eu/v1/x", s.getSelfUrl());
        assertFalse(s.getTileable());
        assertNotNull(s.getTileableReason());
    }

    @Test
    void normalizeRejectsGarbage() {
        assertNull(CdseStacService.normalize(null));
        assertNull(CdseStacService.normalize(node("{}")));
        assertNull(CdseStacService.normalize(node("{\"id\":\"  \"}")));
    }

    @Test
    void validationRejectsBadInput() {
        CdseStacService svc = stub("{\"features\":[]}", new AtomicInteger(), null, 0);
        double[] ok = {13.0, 52.3, 13.8, 52.7};
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(null, "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 10));
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(new double[]{13.8, 52.3, 13.0, 52.7}, "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 10));
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(new double[]{-200, 0, 0, 0}, "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 10));
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(ok, "not-a-date", "2024-06-10T00:00:00Z", null, 10));
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(ok, "2024-06-10T00:00:00Z", "2024-06-01T00:00:00Z", null, 10));
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(ok, "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", 101.0, 10));
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(ok, "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 0));
        assertThrows(IllegalArgumentException.class,
                () -> svc.search(ok, "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 51));
    }

    @Test
    void cloudFilterAppliesClientSide() {
        String body = "{\"features\":[" + FEATURE + "," + FEATURE_CLOUDY + "]}";
        CdseStacService svc = stub(body, new AtomicInteger(), null, 0);
        CdseStacService.SearchResult r = svc.search(
                new double[]{13.0, 52.3, 13.8, 52.7},
                "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", 20.0, 10);
        assertEquals(1, r.scenes().size());
        assertEquals(1, r.filteredOut());
        assertTrue(r.scenes().get(0).getItemId().startsWith("S2A_"));
    }

    @Test
    void retryThenSucceeds() {
        String body = "{\"features\":[" + FEATURE + "]}";
        AtomicInteger calls = new AtomicInteger();
        CdseStacService svc = stub(body, calls, new IllegalStateException("boom"), 2);
        CdseStacService.SearchResult r = svc.search(
                new double[]{13.0, 52.3, 13.8, 52.7},
                "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 10);
        assertEquals(1, r.scenes().size());
        assertEquals(3, calls.get());
    }

    @Test
    void retryExhaustedFailsExplicit() {
        AtomicInteger calls = new AtomicInteger();
        CdseStacService svc = stub("", calls, new IllegalStateException("down"), 99);
        assertThrows(IllegalStateException.class, () -> svc.search(
                new double[]{13.0, 52.3, 13.8, 52.7},
                "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 10));
        assertEquals(CdseStacService.MAX_RETRIES, calls.get());
    }

    @Test
    void rateLimitPropagatesWithoutRetry() {
        AtomicInteger calls = new AtomicInteger();
        CdseStacService svc = stub("", calls, new RateLimitedException("throttled"), 99);
        assertThrows(RateLimitedException.class, () -> svc.search(
                new double[]{13.0, 52.3, 13.8, 52.7},
                "2024-06-01T00:00:00Z", "2024-06-10T00:00:00Z", null, 10));
        assertEquals(1, calls.get());
    }

    @Test
    void constructorRejectsNonCdseHost() {
        assertThrows(IllegalArgumentException.class,
                () -> new CdseStacService("https://evil.example.com/v1", HttpClient.newHttpClient()));
    }

    @Test
    void getItemValidatesAndNormalizes() {
        CdseStacService svc = stub(FEATURE, new AtomicInteger(), null, 0);
        assertThrows(IllegalArgumentException.class, () -> svc.getItem("sentinel-1-grd", "S2A_X"));
        assertThrows(IllegalArgumentException.class, () -> svc.getItem(null, "  "));
        assertThrows(IllegalArgumentException.class, () -> svc.getItem(null, "a/../b"));
        StacScene s = svc.getItem(null, "S2A_MSIL2A_20240609T102031_N0510_R065_T33UVU_20240609T163346");
        assertEquals("S2A_MSIL2A_20240609T102031_N0510_R065_T33UVU_20240609T163346", s.getItemId());
        assertNotNull(s.getAcquiredAt());
    }

    @Test
    void canonicalBytesStable() {
        StacScene a = CdseStacService.normalize(node(FEATURE));
        StacScene b = CdseStacService.normalize(node(FEATURE));
        assertArrayEquals(CdseStacService.canonicalBytes(a), CdseStacService.canonicalBytes(b));
    }
}
