package com.military.intelligence.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;

class RateLimitServiceTest {

    @SuppressWarnings("unchecked")
    private RateLimitService withRedis(Long... counts) {
        RedisTemplate<String, Object> redis = Mockito.mock(RedisTemplate.class);
        var seq = new java.util.ArrayDeque<Long>(java.util.List.of(counts));
        Mockito.when(redis.execute(
                any(RedisScript.class),
                any(RedisSerializer.class),
                any(RedisSerializer.class),
                anyList(),
                any()
        )).thenAnswer(i -> seq.isEmpty() ? 99L : seq.poll());
        return new RateLimitService(redis);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisCountersEnforcedViaAtomicLuaScript() {
        RedisTemplate<String, Object> redis = Mockito.mock(RedisTemplate.class);
        var seq = new java.util.ArrayDeque<Long>(List.of(1L, 2L, 31L));
        Mockito.when(redis.execute(
                any(RedisScript.class),
                any(RedisSerializer.class),
                any(RedisSerializer.class),
                anyList(),
                any()
        )).thenAnswer(i -> seq.isEmpty() ? 99L : seq.poll());

        var svc = new RateLimitService(redis);
        assertTrue(svc.allow("k", 30, Duration.ofMinutes(1)).allowed());
        assertTrue(svc.allow("k", 30, Duration.ofMinutes(1)).allowed());
        var d = svc.allow("k", 30, Duration.ofMinutes(1));
        assertFalse(d.allowed());
        assertFalse(d.degraded());

        ArgumentCaptor<RedisScript<Long>> scriptCaptor = ArgumentCaptor.forClass(RedisScript.class);
        ArgumentCaptor<RedisSerializer<?>> argsSerializerCaptor = ArgumentCaptor.forClass(RedisSerializer.class);
        ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object> ttlCaptor = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(redis, Mockito.times(3)).execute(
                scriptCaptor.capture(),
                argsSerializerCaptor.capture(),
                any(RedisSerializer.class),
                keysCaptor.capture(),
                ttlCaptor.capture()
        );
        String lua = scriptCaptor.getValue().getScriptAsString();
        assertTrue(lua.contains("INCR"));
        assertTrue(lua.contains("PEXPIRE"));
        assertTrue(lua.contains("PTTL"));
        assertInstanceOf(StringRedisSerializer.class, argsSerializerCaptor.getValue());
        assertTrue(keysCaptor.getValue().get(0).startsWith("ratelimit:k:"));
        assertEquals("65000", ttlCaptor.getValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisNullOrExceptionFallsBackLocally() {
        RedisTemplate<String, Object> nullRedis = Mockito.mock(RedisTemplate.class);
        Mockito.when(nullRedis.execute(
                any(RedisScript.class),
                any(RedisSerializer.class),
                any(RedisSerializer.class),
                anyList(),
                any()
        )).thenReturn(null);
        var nullSvc = new RateLimitService(nullRedis);
        assertTrue(nullSvc.allow("k", 1, Duration.ofMinutes(1)).degraded());
        var nullBlocked = nullSvc.allow("k", 1, Duration.ofMinutes(1));
        assertFalse(nullBlocked.allowed());
        assertTrue(nullBlocked.degraded());

        RedisTemplate<String, Object> failingRedis = Mockito.mock(RedisTemplate.class);
        Mockito.when(failingRedis.execute(
                any(RedisScript.class),
                any(RedisSerializer.class),
                any(RedisSerializer.class),
                anyList(),
                any()
        )).thenThrow(new RuntimeException("down"));
        var svc = new RateLimitService(failingRedis);
        assertTrue(svc.allow("k", 2, Duration.ofMinutes(1)).allowed());
        assertTrue(svc.allow("k", 2, Duration.ofMinutes(1)).allowed());
        var d = svc.allow("k", 2, Duration.ofMinutes(1));
        assertFalse(d.allowed());
        assertTrue(d.degraded());
    }

    @Test
    void localLimiterFloodDoesNotWipeBlockedKeys() {
        var svc = new RateLimitService(null, 5);
        assertTrue(svc.allow("attacker", 2, Duration.ofMinutes(1)).allowed());
        assertTrue(svc.allow("attacker", 2, Duration.ofMinutes(1)).allowed());
        assertFalse(svc.allow("attacker", 2, Duration.ofMinutes(1)).allowed());

        for (int i = 0; i < 20; i++) {
            assertTrue(svc.allow("bot-" + i, 2, Duration.ofMinutes(1)).allowed());
        }

        var stillBlocked = svc.allow("attacker", 2, Duration.ofMinutes(1));
        assertFalse(stillBlocked.allowed());
        assertTrue(stillBlocked.degraded());
    }

    @Test
    void localLimiterFullyBlockedTableRejectsOverflowWithoutEvictingBlocks() {
        var svc = new RateLimitService(null, 5);
        for (int i = 0; i < 5; i++) {
            assertTrue(svc.allow("blocked-" + i, 1, Duration.ofMinutes(1)).allowed());
            assertFalse(svc.allow("blocked-" + i, 1, Duration.ofMinutes(1)).allowed());
        }

        var overflow = svc.allow("new-ip", 1, Duration.ofMinutes(1));
        assertFalse(overflow.allowed());
        assertTrue(overflow.degraded());

        for (int i = 0; i < 5; i++) {
            assertFalse(svc.allow("blocked-" + i, 1, Duration.ofMinutes(1)).allowed());
        }
    }

    @Test
    void clientIpIgnoresSpoofedXffByDefault() {
        var req = Mockito.mock(jakarta.servlet.http.HttpServletRequest.class);
        Mockito.when(req.getRemoteAddr()).thenReturn("9.9.9.9");
        Mockito.when(req.getHeader("X-Forwarded-For")).thenReturn("1.2.3.4");
        assertEquals("9.9.9.9", RateLimitService.clientIp(req));
        assertEquals("unknown", RateLimitService.clientIp(null));
    }
}
