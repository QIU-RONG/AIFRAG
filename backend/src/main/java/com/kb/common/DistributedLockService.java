package com.kb.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight Redis distributed lock (SET NX PX + Lua compare-and-delete release)
 * with automatic in-memory fallback when Redis is unavailable or unconfigured.
 */
@Service
public class DistributedLockService {

    private static final Logger log = LoggerFactory.getLogger(DistributedLockService.class);

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT;
    private static final DefaultRedisScript<Long> RENEW_SCRIPT;

    static {
        UNLOCK_SCRIPT = new DefaultRedisScript<>();
        UNLOCK_SCRIPT.setResultType(Long.class);
        UNLOCK_SCRIPT.setScriptText("""
                if redis.call('GET', KEYS[1]) == ARGV[1] then
                  return redis.call('DEL', KEYS[1])
                else
                  return 0
                end
                """);

        RENEW_SCRIPT = new DefaultRedisScript<>();
        RENEW_SCRIPT.setResultType(Long.class);
        RENEW_SCRIPT.setScriptText("""
                if redis.call('GET', KEYS[1]) == ARGV[1] then
                  return redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[2]))
                else
                  return 0
                end
                """);
    }

    private final StringRedisTemplate redisTemplate;
    private final Clock clock;
    private final ConcurrentHashMap<String, LocalEntry> localLocks = new ConcurrentHashMap<>();

    @Autowired
    public DistributedLockService(StringRedisTemplate redisTemplate) {
        this(redisTemplate, Clock.systemUTC());
    }

    DistributedLockService(StringRedisTemplate redisTemplate, Clock clock) {
        this.redisTemplate = redisTemplate;
        this.clock = clock;
    }

    public static DistributedLockService localOnly() {
        return new DistributedLockService(null, Clock.systemUTC());
    }

    public boolean tryLock(String key, String token, Duration ttl) {
        long ttlMs = Math.max(1000L, ttl.toMillis());
        if (redisTemplate != null) {
            try {
                Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, token, Duration.ofMillis(ttlMs));
                return Boolean.TRUE.equals(acquired);
            } catch (Exception e) {
                log.warn("Redis tryLock failed for {}, falling back to local lock: {}", key, e.toString());
            }
        }
        return tryLockLocal(key, token, ttlMs);
    }

    public boolean isLocked(String key) {
        if (redisTemplate != null) {
            try {
                Boolean exists = redisTemplate.hasKey(key);
                return Boolean.TRUE.equals(exists);
            } catch (Exception e) {
                log.warn("Redis isLocked failed for {}, checking local lock: {}", key, e.toString());
            }
        }
        LocalEntry entry = localLocks.get(key);
        if (entry == null) {
            return false;
        }
        if (entry.expiresAtMs <= clock.millis()) {
            localLocks.remove(key, entry);
            return false;
        }
        return true;
    }

    public boolean renew(String key, String token, Duration ttl) {
        long ttlMs = Math.max(1000L, ttl.toMillis());
        if (redisTemplate != null) {
            try {
                Long res = redisTemplate.execute(RENEW_SCRIPT, List.of(key), token, String.valueOf(ttlMs));
                return res != null && res > 0;
            } catch (Exception e) {
                log.warn("Redis renew failed for {}, falling back to local lock: {}", key, e.toString());
            }
        }
        LocalEntry current = localLocks.get(key);
        if (current != null && current.token.equals(token) && current.expiresAtMs > clock.millis()) {
            return localLocks.replace(key, current, new LocalEntry(token, clock.millis() + ttlMs));
        }
        return false;
    }

    public void unlock(String key, String token) {
        if (redisTemplate != null) {
            try {
                redisTemplate.execute(UNLOCK_SCRIPT, List.of(key), token);
            } catch (Exception e) {
                log.warn("Redis unlock failed for {}: {}", key, e.toString());
            }
        }
        localLocks.computeIfPresent(key, (k, entry) -> entry.token.equals(token) ? null : entry);
    }

    private boolean tryLockLocal(String key, String token, long ttlMs) {
        long now = clock.millis();
        long expiresAt = now + ttlMs;
        final boolean[] acquired = {false};
        localLocks.compute(key, (k, existing) -> {
            if (existing == null || existing.expiresAtMs <= now) {
                acquired[0] = true;
                return new LocalEntry(token, expiresAt);
            }
            return existing;
        });
        return acquired[0];
    }

    private record LocalEntry(String token, long expiresAtMs) {
    }
}
