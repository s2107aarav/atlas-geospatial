package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class LlmCopilotService {

    /** Generative output is untrusted: only these values may leave this service. */
    public static final java.util.Set<String> TERRAIN_ALLOWLIST = java.util.Set.of(
            "Forest", "Highway", "Industrial", "River", "Residential", "SeaLake",
            "AnnualCrop", "Pasture", "HerbaceousVegetation", "PermanentCrop");
    public static final java.util.Set<String> MODE_ALLOWLIST =
            java.util.Set.of("HYBRID", "PRITHVI_ONLY", "SPECTRAL_ONLY");
    public static final java.util.Set<String> INTENT_ALLOWLIST =
            java.util.Set.of("SEARCH", "SYSTEM_TELEMETRY");

    /** Bounded: a stuck local model must not pin a request thread. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

    private static final Logger log = LoggerFactory.getLogger(LlmCopilotService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient;

    @Value("${llm.api.url:http://localhost:11434/v1/chat/completions}")
    private String llmApiUrl;

    @Value("${llm.model.name:qwen2.5:3b}")
    private String llmModelName;

    public LlmCopilotService() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    private static final String SYSTEM_PROMPT =
        "You are an Atlas geospatial query parser. " +
        "Extract the intent and target from the user's natural language query. " +
        "You must output ONLY valid JSON without any markdown formatting or extra text. " +
        "The JSON MUST match this exact structure: " +
        "{ \"intent\": \"SEARCH\", \"terrainClass\": \"...\", \"locationName\": \"...\", \"searchMode\": \"HYBRID\", \"replyText\": \"...\" } " +
        "Rules: " +
        "1. terrainClass MUST be exactly one of: [\"Forest\", \"Highway\", \"Industrial\", \"River\", \"Residential\", \"SeaLake\", \"AnnualCrop\", \"Pasture\", \"HerbaceousVegetation\", \"PermanentCrop\"]. Map the user's query to the closest class (e.g. 'factories' -> 'Industrial', 'trees' -> 'Forest'). " +
        "2. locationName should be the geographic area mentioned (e.g. 'Germany'), or null if none. " +
        "3. replyText should be a brief, factual status acknowledgment (e.g. 'Querying indexed industrial tiles in Germany...'). " +
        "4. If the user asks for system status, telemetry, or diagnostic, set intent to 'SYSTEM_TELEMETRY' and terrainClass to null.";

    public String parserId() {
        return "llm:" + llmModelName;
    }

    public Map<String, Object> parseQuery(String userQuery) {
        try {
            Map<String, Object> systemMessage = Map.of("role", "system", "content", SYSTEM_PROMPT);
            Map<String, Object> userMessage = Map.of("role", "user", "content", userQuery);

            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", llmModelName);
            requestBody.put("messages", List.of(systemMessage, userMessage));
            requestBody.put("temperature", 0.1);
            // Request JSON format to ensure strict parsing if supported by the engine
            requestBody.put("response_format", Map.of("type", "json_object"));

            String jsonPayload = objectMapper.writeValueAsString(requestBody);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(llmApiUrl))
                    .header("Content-Type", "application/json")
                    .timeout(REQUEST_TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                Map<String, Object> responseMap = objectMapper.readValue(response.body(), Map.class);
                List<Map<String, Object>> choices = (List<Map<String, Object>>) responseMap.get("choices");
                if (choices != null && !choices.isEmpty()) {
                    Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
                    Object rawContent = message != null ? message.get("content") : null;
                    if (!(rawContent instanceof String contentStr)) {
                        return null;
                    }
                    return parseLlmContent(objectMapper, contentStr);
                }
            } else {
                log.warn("LLM API returned status code {}: {}", response.statusCode(), response.body());
            }
        } catch (Exception e) {
            log.error("Failed to parse query via local LLM: {}", e.getMessage());
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseLlmContent(ObjectMapper mapper, String rawContent) throws Exception {
        if (rawContent == null) {
            return null;
        }
        String content = rawContent.trim();
        if (content.isEmpty()) {
            return null;
        }
        if (content.startsWith("```json")) {
            content = content.substring(7);
        } else if (content.startsWith("```")) {
            content = content.substring(3);
        }
        if (content.endsWith("```")) {
            content = content.substring(0, content.length() - 3);
        }
        String cleaned = content.trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        return sanitize(mapper.readValue(cleaned, Map.class));
    }

    /**
     * Allowlist gate for generative output. Drops unknown keys (notably any
     * coordinates/bounds the model might invent — names only, never coords),
     * rejects off-allowlist classes/modes, truncates free text. Returns null
     * when the output is unusable so the caller falls back to MiniLM/heuristics.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> sanitize(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) return null;
        Object intent = raw.get("intent");
        if (intent == null || !INTENT_ALLOWLIST.contains(String.valueOf(intent))) return null;
        Object terrain = raw.get("terrainClass");
        if (terrain != null && !TERRAIN_ALLOWLIST.contains(String.valueOf(terrain))) {
            log.warn("LLM terrainClass off allowlist: {}", terrain);
            return null;
        }
        Object mode = raw.get("searchMode");
        if (mode != null && !MODE_ALLOWLIST.contains(String.valueOf(mode))) {
            log.warn("LLM searchMode off allowlist: {}", mode);
            return null;
        }
        Map<String, Object> out = new HashMap<>();
        out.put("intent", String.valueOf(intent));
        out.put("terrainClass", terrain == null ? null : String.valueOf(terrain));
        Object loc = raw.get("locationName");
        out.put("locationName", loc == null ? null : truncate(String.valueOf(loc), 200));
        out.put("searchMode", mode == null ? "HYBRID" : String.valueOf(mode));
        Object reply = raw.get("replyText");
        out.put("replyText", reply == null ? null : truncate(String.valueOf(reply), 500));
        return out;
    }

    private static String truncate(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n);
    }
}
