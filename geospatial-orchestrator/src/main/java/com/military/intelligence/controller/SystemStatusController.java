package com.military.intelligence.controller;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.beans.factory.annotation.Value;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/intelligence/system")
public class SystemStatusController {

    @Value("${prithvi.model-id:ibm-nasa-geospatial/Prithvi-EO-1.0-100M}")
    private String configuredModelId;

    @PersistenceContext
    private EntityManager entityManager;

    private final ConnectionFactory rabbitConnectionFactory;
    private final RedisConnectionFactory redisConnectionFactory;
    private final com.military.intelligence.service.RlsService rls;

    public SystemStatusController(ConnectionFactory rabbitConnectionFactory, RedisConnectionFactory redisConnectionFactory,
                                  com.military.intelligence.service.RlsService rls) {
        this.rabbitConnectionFactory = rabbitConnectionFactory;
        this.redisConnectionFactory = redisConnectionFactory;
        this.rls = rls;
    }

    private volatile Map<String, Object> cached = null;
    private volatile long cachedAt = 0;

    @GetMapping("/status")
    public ResponseEntity<?> getSystemStatus() {
        long now = System.currentTimeMillis();
        Map<String, Object> hit = cached;
        if (hit != null && now - cachedAt < 30_000) {
            return ResponseEntity.ok(hit);
        }
        Map<String, Object> status = new HashMap<>();

        // 1. PostgreSQL & Vector Health
        boolean dbUp = false;
        long totalCount = 0;
        Map<String, Long> modelsMap = new HashMap<>();
        Object embeddingDim = null;

        try {
            Query totalQuery = entityManager.createNativeQuery("SELECT COUNT(*) FROM tactical_terrain");
            totalCount = ((Number) totalQuery.getSingleResult()).longValue();

            Query modelQuery = entityManager.createNativeQuery(
                "SELECT COALESCE(embedding_model, 'unknown'), COUNT(*) FROM tactical_terrain GROUP BY embedding_model"
            );
            @SuppressWarnings("unchecked")
            java.util.List<Object[]> modelCounts = modelQuery.getResultList();
            for (Object[] row : modelCounts) {
                modelsMap.put(String.valueOf(row[0]), ((Number) row[1]).longValue());
            }

            Query dimensionQuery = entityManager.createNativeQuery(
                "SELECT vector_dims(embedding) FROM tactical_terrain WHERE embedding IS NOT NULL LIMIT 1"
            );
            java.util.List<?> dimensions = dimensionQuery.getResultList();
            if (!dimensions.isEmpty()) {
                embeddingDim = dimensions.get(0);
            }
            dbUp = true;
        } catch (Exception e) {
            // Don't leak JDBC/SQL internals to unauthenticated clients
            status.put("dbError", "Database unavailable");
        }

        // 2. RabbitMQ Health
        boolean rabbitUp = false;
        try (var conn = rabbitConnectionFactory.createConnection()) {
            rabbitUp = conn.isOpen();
        } catch (Exception e) {
            status.put("rabbitError", "Broker unavailable");
        }

        // 3. Redis Health
        boolean redisUp = false;
        try (var conn = redisConnectionFactory.getConnection()) {
            String ping = conn.ping();
            redisUp = "PONG".equalsIgnoreCase(ping);
        } catch (Exception e) {
            status.put("redisError", "Cache unavailable");
        }

        boolean allHealthy = dbUp && rabbitUp && redisUp;
        status.put("status", allHealthy ? "UP" : (dbUp ? "DEGRADED" : "DOWN"));
        status.put("databaseStatus", dbUp ? "UP" : "DOWN");
        status.put("rabbitMqStatus", rabbitUp ? "UP" : "DOWN");
        status.put("redisStatus", redisUp ? "UP" : "DOWN");
        status.put("activeModel", configuredModelId);
        status.put("embeddingDim", embeddingDim);
        status.put("totalVectors", totalCount);
        status.put("modelsDistribution", modelsMap);
        status.put("timestamp", System.currentTimeMillis());

        cached = allHealthy ? status : null;
        cachedAt = allHealthy ? now : 0;
        return ResponseEntity.ok(status);
    }

    /** Phase 17: RLS posture visibility (roles? policies? session role?). */
    @GetMapping("/rls-status")
    public ResponseEntity<?> rlsStatus() {
        try {
            return ResponseEntity.ok(rls.status());
        } catch (Exception ex) {
            return ResponseEntity.internalServerError().body(Map.of("error", "RLS status failed"));
        }
    }
}
