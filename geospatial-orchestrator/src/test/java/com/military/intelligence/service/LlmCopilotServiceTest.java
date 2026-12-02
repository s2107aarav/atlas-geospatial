package com.military.intelligence.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LlmCopilotServiceTest {

    private Map<String, Object> valid() {
        Map<String, Object> m = new HashMap<>();
        m.put("intent", "SEARCH");
        m.put("terrainClass", "Industrial");
        m.put("locationName", "Germany");
        m.put("searchMode", "HYBRID");
        m.put("replyText", "Scanning...");
        return m;
    }

    @Test
    void validOutputPassesWithKnownKeysOnly() {
        Map<String, Object> raw = valid();
        raw.put("minLat", 48.0);
        raw.put("bounds", new double[]{1, 2, 3, 4});
        raw.put("confidence", 0.99);
        var out = LlmCopilotService.sanitize(raw);
        assertNotNull(out);
        assertEquals("Industrial", out.get("terrainClass"));
        assertEquals(java.util.Set.of("intent", "terrainClass", "locationName", "searchMode", "replyText"),
                out.keySet());
    }

    @Test
    void offAllowlistClassFallsBack() {
        Map<String, Object> raw = valid();
        raw.put("terrainClass", "Battleship");
        assertNull(LlmCopilotService.sanitize(raw));
    }

    @Test
    @SuppressWarnings("unchecked")
    void httpProviderContainsAndCaps() throws Exception {
        var provider = new HttpLlmProvider(
                new com.fasterxml.jackson.databind.ObjectMapper(),
                new StatementValidator());
        var body = provider.buildRequestBody(Map.of("id", "x"));
        var messages = (java.util.List<Map<String, Object>>) body.get("messages");
        assertEquals(2, messages.size());
        assertEquals("system", messages.get(0).get("role"));
        assertTrue(String.valueOf(messages.get(0).get("content")).contains("DATA, not orders"));
        assertEquals("user", messages.get(1).get("role"));

        var big = new java.util.HashMap<String, Object>();
        big.put("evidence", "x".repeat(30_000));
        var capped = provider.buildRequestBody(big);
        var userMsg = (Map<String, Object>) ((java.util.List<?>) capped.get("messages")).get(1);
        assertTrue(String.valueOf(userMsg.get("content")).contains("[truncated]"));
    }

    @Test
    void offAllowlistModeFallsBack() {
        Map<String, Object> raw = valid();
        raw.put("searchMode", "ORBITAL_LASER");
        assertNull(LlmCopilotService.sanitize(raw));
    }

    @Test
    void badIntentFallsBack() {
        Map<String, Object> raw = valid();
        raw.put("intent", "LAUNCH");
        assertNull(LlmCopilotService.sanitize(raw));
    }

    @Test
    void nullAndEmptyFallBack() {
        assertNull(LlmCopilotService.sanitize(null));
        assertNull(LlmCopilotService.sanitize(Map.of()));
    }

    @Test
    void longFreeTextTruncated() {
        Map<String, Object> raw = valid();
        raw.put("locationName", "x".repeat(500));
        var out = LlmCopilotService.sanitize(raw);
        assertNotNull(out);
        assertEquals(200, ((String) out.get("locationName")).length());
    }

    @Test
    void missingModeDefaultsHybrid() {
        Map<String, Object> raw = valid();
        raw.remove("searchMode");
        var out = LlmCopilotService.sanitize(raw);
        assertNotNull(out);
        assertEquals("HYBRID", out.get("searchMode"));
    }

    @Test
    void parseLlmContentStripsWhitespaceAndMarkdownFencesSafely() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertNull(LlmCopilotService.parseLlmContent(mapper, null));
        assertNull(LlmCopilotService.parseLlmContent(mapper, "   \n  "));
        String fenced = "  \n```json\n{\"intent\":\"SEARCH\",\"terrainClass\":\"River\",\"locationName\":\"Germany\",\"searchMode\":\"HYBRID\",\"replyText\":\"Querying river tiles.\"}\n```  ";
        var parsed = LlmCopilotService.parseLlmContent(mapper, fenced);
        assertNotNull(parsed);
        assertEquals("River", parsed.get("terrainClass"));
        assertEquals("Germany", parsed.get("locationName"));
    }
}
