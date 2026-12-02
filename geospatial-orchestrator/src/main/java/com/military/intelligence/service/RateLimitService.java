package com.military.intelligence.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.serializer.GenericToStringSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Distributed rate limiting with atomic Redis Lua execution and
 * throttle-preserving bounded local fallback when Redis is unavailable.
 */
@Service
public class RateLimitService {

    public record Decision(boolean allowed, boolean degraded) {}

    private static final int DEFAULT_MEMORY_MAX_KEYS = 20000;

    private static final DefaultRedisScript<Long> INCREMENT_WITH_EXPIRE = new DefaultRedisScript<>(
        "local current = redis.call('INCR', KEYS[1])\n"
        + "if current == 1 or redis.call('PTTL', KEYS[1]) == -1 then\n"
        + "  redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))\n"
        + "end\n"
        + "return current",
        Long.class
    );

    private static final RedisSerializer<Long> LONG_RESULT_SERIALIZER =
        new GenericToStringSerializer<>(Long.class);

    private final RedisTemplate<String, Object> redis;
    private final ConcurrentHashMap<String, Window> memory = new ConcurrentHashMap<>();
    private final int memoryMaxKeys;
    private final Object evictionLock = new Object();

    private record Window(long resetAt, int limit, AtomicLong count) {}

    @Autowired
    public RateLimitService(RedisTemplate<String, Object> redis) {
        this(redis, DEFAULT_MEMORY_MAX_KEYS);
    }

    RateLimitService(RedisTemplate<String, Object> redis, int memoryMaxKeys) {
        if (memoryMaxKeys < 1) {
            throw new IllegalArgumentException("memoryMaxKeys must be >= 1");
        }
        this.redis = redis;
        this.memoryMaxKeys = memoryMaxKeys;
    }

    public Decision allow(String key, int limit, Duration window) {
        long windowMs = (window == null || window.toMillis() <= 0) ? 1000L : window.toMillis();
        if (redis == null) {
            return allowLocal(key, limit, windowMs);
        }
        String rkey = "ratelimit:" + key + ":" + (System.currentTimeMillis() / windowMs);
        try {
            long ttlMs = windowMs + 5_000L;
            Long n = redis.execute(
                INCREMENT_WITH_EXPIRE,
                StringRedisSerializer.UTF_8,
                LONG_RESULT_SERIALIZER,
                List.of(rkey),
                String.valueOf(ttlMs)
            );
            if (n == null) {
                return allowLocal(key, limit, windowMs);
            }
            return new Decision(n <= limit, false);
        } catch (Exception e) {
            return allowLocal(key, limit, windowMs);
        }
    }

    private Decision allowLocal(String key, int limit, long windowMs) {
        long now = System.currentTimeMillis();
        Window existing = memory.get(key);
        if (existing != null && now < existing.resetAt()) {
            long count = existing.count().incrementAndGet();
            return new Decision(count <= limit, true);
        }

        synchronized (evictionLock) {
            long currentNow = System.currentTimeMillis();
            if (!memory.containsKey(key) && memory.size() >= memoryMaxKeys) {
                memory.entrySet().removeIf(e -> currentNow >= e.getValue().resetAt());
            }
            while (!memory.containsKey(key) && memory.size() >= memoryMaxKeys) {
                Map.Entry<String, Window> victim = null;
                for (Map.Entry<String, Window> e : memory.entrySet()) {
                    Window entryWindow = e.getValue();
                    if (entryWindow.count().get() < entryWindow.limit()) {
                        if (victim == null || entryWindow.resetAt() < victim.getValue().resetAt()) {
                            victim = e;
                        }
                    }
                }
                if (victim == null) {
                    // All capacity is occupied by active throttled keys; preserve every block.
                    return new Decision(false, true);
                }
                memory.remove(victim.getKey(), victim.getValue());
            }
            Window w = memory.compute(key, (k, old) -> {
                if (old == null || currentNow >= old.resetAt()) {
                    return new Window(currentNow + windowMs, limit, new AtomicLong(1));
                }
                old.count().incrementAndGet();
                return old;
            });
            return new Decision(w.count().get() <= limit, true);
        }
    }

    public static String clientIp(jakarta.servlet.http.HttpServletRequest request) {
        if (request == null || request.getRemoteAddr() == null) return "unknown";
        // X-Forwarded-For is client-controlled: trust it only behind a
        // configured trusted proxy, else any client could rotate identities.
        if ("true".equalsIgnoreCase(System.getenv("TRUST_PROXY"))) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
        }
        return request.getRemoteAddr();
    }

    public static Map<String, Object> limited() {
        return Map.of("error", "rate limit exceeded; wait a minute and retry once");
    }
}
