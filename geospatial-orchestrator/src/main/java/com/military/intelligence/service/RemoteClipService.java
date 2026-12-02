package com.military.intelligence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * real GeoRSCLIP text embeddings via the worker CLIP endpoint.
 * Vectors are accepted only with isPretrained=true and dim=512; anything
 * else is refused. Missing weights surface as 503/unavailable downstream —
 * never as stub vectors (the hash stub was deleted, not bypassed).
 */
@Service
public class RemoteClipService {

    public static final String MODEL = "Zilun/GeoRSCLIP:RS5M_ViT-B-32";
    public static final String REVISION = "4920188e6eba4e711ef9848cfd7cb77e874ee33f";
    public static final int DIM = 512;

    public record ClipVector(List<Double> vector, String model, String revision) {}

    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    public RemoteClipService(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    private String nlpBase() {
        String v = System.getenv("NLP_SERVICE_URL");
        return (v == null || v.isBlank()) ? "http://127.0.0.1:5001" : v;
    }

    /** Calls the worker CLIP endpoint. Overridable in tests. */
    protected Map<String, Object> embedViaHttp(String text) throws Exception {
        Map<String, Object> body = Map.of("text", text);
        HttpRequest req = HttpRequest.newBuilder(URI.create(nlpBase() + "/api/v1/clip/embed-text"))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 503) {
            throw new RemoteClipUnavailableException("GeoRSCLIP weights unavailable on worker");
        }
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("CLIP embed service HTTP " + resp.statusCode());
        }
        return mapper.readValue(resp.body(), new TypeReference<Map<String, Object>>() {});
    }

    public ClipVector embedText(String text) throws Exception {
        if (text == null || text.isBlank() || text.length() > 512) {
            throw new IllegalArgumentException("text query 1..512 chars required");
        }
        Map<String, Object> parsed = embedViaHttp(text.strip());
        if (!Boolean.TRUE.equals(parsed.get("isPretrained"))) {
            throw new IllegalStateException("CLIP embeddings are not pretrained — refused");
        }
        Object dim = parsed.get("dim");
        if (!(dim instanceof Number) || ((Number) dim).intValue() != DIM) {
            throw new IllegalStateException("CLIP dim mismatch — refused");
        }
        if (!MODEL.equals(String.valueOf(parsed.get("model")))
                || !REVISION.equals(String.valueOf(parsed.get("revision")))) {
            throw new IllegalStateException("CLIP model/revision mismatch — refused");
        }
        @SuppressWarnings("unchecked")
        List<Double> vector = (List<Double>) parsed.get("vector");
        if (vector == null || vector.size() != DIM) {
            throw new IllegalStateException("CLIP vector malformed — refused");
        }
        double norm = 0;
        for (double v : vector) {
            if (!Double.isFinite(v)) throw new IllegalStateException("CLIP vector non-finite — refused");
            norm += v * v;
        }
        if (Math.abs(Math.sqrt(norm) - 1.0) > 1e-3) {
            throw new IllegalStateException("CLIP vector not L2-normalized — refused");
        }
        return new ClipVector(vector, MODEL, REVISION);
    }

    public static String toVectorLiteral(List<Double> v) {
        return TextEmbeddingService.toVectorLiteral(v);
    }
}
