package com.kb.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fixed-window rate limiter backed by atomic Redis Lua script, with automatic
 * in-memory fallback when Redis is unreachable so security controls degrade
 * gracefully without taking down API requests.
 */
@Service
public class RateLimitService {

    private static final Logger log = LoggerFactory.getLogger(RateLimitService.class);
    private static final String KEY_PREFIX = "kb:ratelimit:";
    private static final int MAX_LOCAL_KEYS = 10_000;

    private static final DefaultRedisScript<List> INCREMENT_SCRIPT;

    static {
        INCREMENT_SCRIPT = new DefaultRedisScript<>();
        INCREMENT_SCRIPT.setResultType(List.class);
        INCREMENT_SCRIPT.setScriptText("""
                local current = redis.call('INCR', KEYS[1])
                if current == 1 then
                  redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                end
                local ttl = redis.call('TTL', KEYS[1])
                if ttl < 0 then
                  redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                  ttl = tonumber(ARGV[1])
                end
                return {current, ttl}
                """);
    }

    private final StringRedisTemplate redisTemplate;
    private final Clock clock;
    private final ConcurrentHashMap<String, LocalWindow> localWindows = new ConcurrentHashMap<>();

    @Autowired
    public RateLimitService(StringRedisTemplate redisTemplate) {
        this(redisTemplate, Clock.systemUTC());
    }

    RateLimitService(StringRedisTemplate redisTemplate, Clock clock) {
        this.redisTemplate = redisTemplate;
        this.clock = clock;
    }

    public Decision check(String bucket, String subject, int limit, int windowSeconds) {
        if (limit <= 0 || windowSeconds <= 0) {
            return new Decision(true, limit, Math.max(0, limit), 0);
        }
        String key = KEY_PREFIX + bucket + ":" + subject;
        if (redisTemplate != null) {
            try {
                @SuppressWarnings("unchecked")
                List<Object> result = redisTemplate.execute(
                        INCREMENT_SCRIPT, List.of(key), String.valueOf(windowSeconds));
                if (result != null && result.size() >= 2) {
                    long count = toLong(result.get(0), 1);
                    long ttl = Math.max(1, toLong(result.get(1), windowSeconds));
                    boolean allowed = count <= limit;
                    int remaining = (int) Math.max(0, limit - count);
                    return new Decision(allowed, limit, remaining, allowed ? 0 : ttl);
                }
            } catch (Exception e) {
                log.warn("Redis rate limiter unavailable, falling back to local memory: {}", e.toString());
            }
        }
        return checkLocal(key, limit, windowSeconds);
    }

    private Decision checkLocal(String key, int limit, int windowSeconds) {
        long nowMs = clock.millis();
        long windowMs = windowSeconds * 1000L;
        if (localWindows.size() > MAX_LOCAL_KEYS) {
            localWindows.entrySet().removeIf(entry -> entry.getValue().expiresAtMs <= nowMs);
        }
        LocalWindow window = localWindows.compute(key, (k, existing) -> {
            if (existing == null || existing.expiresAtMs <= nowMs) {
                return new LocalWindow(nowMs + windowMs);
            }
            return existing;
        });
        int count = window.counter.incrementAndGet();
        boolean allowed = count <= limit;
        int remaining = Math.max(0, limit - count);
        long retryAfter = allowed ? 0 : Math.max(1, (window.expiresAtMs - nowMs + 999) / 1000);
        return new Decision(allowed, limit, remaining, retryAfter);
    }

    private long toLong(Object value, long fallback) {
        if (value instanceof Number num) {
            return num.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(value.toString());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public record Decision(boolean allowed, int limit, int remaining, long retryAfterSeconds) {
    }

    private static final class LocalWindow {
        final long expiresAtMs;
        final AtomicInteger counter = new AtomicInteger(0);

        LocalWindow(long expiresAtMs) {
            this.expiresAtMs = expiresAtMs;
        }
    }
}
