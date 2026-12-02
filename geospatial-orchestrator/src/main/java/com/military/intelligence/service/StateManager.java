package com.military.intelligence.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.StatePayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

@Service
public class StateManager {

    private static final Logger log = LoggerFactory.getLogger(StateManager.class);
    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper mapper;
    private static final String PREFIX = "task:";

    public StateManager(RedisTemplate<String, Object> redisTemplate, ObjectMapper mapper) {
        this.redisTemplate = redisTemplate;
        this.mapper = mapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    /** Phase 4 fix: persist as explicit JSON string — GenericJackson2JsonRedisSerializer
     *  drops Java type info, so instanceof-reads always missed. String round-trip it. */
    public boolean reserveTask(UUID taskId) {
        try {
            String initial = mapper.writeValueAsString(new StatePayload(
                    com.military.intelligence.domain.TaskStatus.QUEUED, null, null, null, null));
            return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(
                    PREFIX + taskId, initial, Duration.ofHours(24)));
        } catch (Exception e) {
            throw new IllegalStateException("Task state store unavailable", e);
        }
    }

    public void updateState(UUID taskId, StatePayload payload) {
        try {
            String json = mapper.writeValueAsString(payload);
            redisTemplate.opsForValue().set(PREFIX + taskId.toString(), json, Duration.ofHours(24));
        } catch (Exception e) {
            throw new RuntimeException("Failed to persist task state", e);
        }
    }

    /**
     * Honesty: never fabricate PROCESSING. Returns null on
     * miss / Redis down / deserialization mismatch so callers can
     * distinguish "unknown" from "still working".
     * Tolerates legacy non-string values by re-serializing then parsing.
     */
    public StatePayload getState(UUID taskId) {
        try {
            Object val = redisTemplate.opsForValue().get(PREFIX + taskId.toString());
            if (val == null) {
                return null;
            }
            // Fast path: entries written with @class type info come back typed
            if (val instanceof StatePayload sp) {
                return sp;
            }
            String json = (val instanceof String s) ? s : mapper.writeValueAsString(val);
            // Unwrap double-encoded JSON strings from the pre-fix writer
            json = json.trim();
            if (json.startsWith("\"")) {
                json = mapper.readValue(json, String.class);
            }
            return mapper.readValue(json, StatePayload.class);
        } catch (Exception e) {
            log.warn("getState failed for {}: {}", taskId, e.toString());
            return null;
        }
    }

    public void deleteState(UUID taskId) {
        try {
            redisTemplate.delete(PREFIX + taskId.toString());
        } catch (Exception ignored) {
        }
    }
}
