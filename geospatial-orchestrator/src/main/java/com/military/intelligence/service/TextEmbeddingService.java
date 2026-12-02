package com.military.intelligence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * MiniLM text vectors, stored per evidence chunk in the
 * text_embedding table (native SQL only — no JPA vector mapping exists in
 * this codebase). Vectors come exclusively from the worker NLP service with
 * isPretrained=true; anything else is refused, same guard as image vectors.
 * Chunking mirrors ai-worker/text_embed.py (1500 chars, max 8).
 */
@Service
public class TextEmbeddingService {

    public static final int CHUNK_CHARS = 1500;
    public static final int MAX_CHUNKS = 8;
    public static final int EMBED_BATCH = 32;

    private final EvidenceRepository evidence;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @PersistenceContext
    private EntityManager entityManager;

    public TextEmbeddingService(EvidenceRepository evidence, ObjectMapper mapper) {
        this.evidence = evidence;
        this.mapper = mapper;
    }

    public static List<String> chunk(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        String t = text.strip();
        for (int i = 0; i < Math.min(t.length(), CHUNK_CHARS * MAX_CHUNKS); i += CHUNK_CHARS) {
            out.add(t.substring(i, Math.min(i + CHUNK_CHARS, t.length())));
        }
        return out;
    }

    private String nlpBase() {
        String v = System.getenv("NLP_SERVICE_URL");
        return (v == null || v.isBlank()) ? "http://127.0.0.1:5001" : v;
    }

    /** Calls the worker NLP /embed endpoint. Overridable in tests. */
    protected List<List<Double>> embedViaHttp(List<String> texts) throws Exception {
        Map<String, Object> body = Map.of("texts", texts);
        HttpRequest req = HttpRequest.newBuilder(URI.create(nlpBase() + "/api/v1/nlp/embed"))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("NLP embed service HTTP " + resp.statusCode());
        }
        Map<String, Object> parsed = mapper.readValue(resp.body(),
                new TypeReference<Map<String, Object>>() {});
        if (!Boolean.TRUE.equals(parsed.get("isPretrained"))) {
            throw new IllegalStateException("NLP embeddings are not pretrained — refused");
        }
        @SuppressWarnings("unchecked")
        List<List<Double>> vectors = (List<List<Double>>) parsed.get("vectors");
        if (vectors == null || vectors.size() != texts.size()) {
            throw new IllegalStateException("NLP embed returned mismatched vectors");
        }
        return vectors;
    }

    public static String toVectorLiteral(List<Double> v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(v.get(i));
        }
        return sb.append("]").toString();
    }

    @Transactional
    public int embedEvidence(UUID evidenceId) throws Exception {
        Evidence e = evidence.findById(evidenceId)
                .orElseThrow(() -> new IllegalArgumentException("evidence not found"));
        String text = e.getAnalystNote();
        List<String> chunks = chunk(text);
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("Evidence has no embeddable text");
        }
        entityManager.createNativeQuery("DELETE FROM text_embedding WHERE evidence_id = :vid")
                .setParameter("vid", evidenceId).executeUpdate();
        int done = 0;
        for (int i = 0; i < chunks.size(); i += EMBED_BATCH) {
            List<String> batch = chunks.subList(i, Math.min(i + EMBED_BATCH, chunks.size()));
            List<List<Double>> vectors = embedViaHttp(batch);
            for (int j = 0; j < batch.size(); j++) {
                entityManager.createNativeQuery(
                        "INSERT INTO text_embedding(id, evidence_id, model, dim, embedding, chunk, text_excerpt) "
                        + "VALUES (:id, :vid, :model, 384, CAST(:vec AS vector), :chunk, :ex)")
                        .setParameter("id", UUID.randomUUID())
                        .setParameter("vid", evidenceId)
                        .setParameter("model", "sentence-transformers/all-MiniLM-L6-v2")
                        .setParameter("vec", toVectorLiteral(vectors.get(j)))
                        .setParameter("chunk", i + j)
                        .setParameter("ex", batch.get(j).substring(0, Math.min(500, batch.get(j).length())))
                        .executeUpdate();
                done++;
            }
        }
        return done;
    }

    /** Embeds unembedded DOCUMENT/ANALYST_OBSERVATION rows in an investigation (cap 20). */
    @Transactional
    public Map<String, Object> embedMissing(UUID investigationId) throws Exception {
        @SuppressWarnings("unchecked")
        List<UUID> ids = entityManager.createNativeQuery(
                "SELECT e.id FROM evidence e WHERE e.investigation_id = :iid "
                + "AND e.source_type IN ('DOCUMENT','ANALYST_OBSERVATION') "
                + "AND NOT EXISTS (SELECT 1 FROM text_embedding t WHERE t.evidence_id = e.id) "
                + "LIMIT 20")
                .setParameter("iid", investigationId).getResultList();
        int embedded = 0, skipped = 0;
        List<String> errors = new ArrayList<>();
        for (Object id : ids) {
            UUID vid = (UUID) id;
            try {
                embedEvidence(vid);
                embedded++;
            } catch (IllegalArgumentException ex) {
                skipped++;
            } catch (Exception ex) {
                errors.add(vid + ": " + ex);
            }
        }
        Map<String, Object> out = new HashMap<>();
        out.put("embedded", embedded);
        out.put("skippedBlank", skipped);
        out.put("errors", errors);
        return out;
    }
}
