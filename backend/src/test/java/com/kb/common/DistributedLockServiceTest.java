package com.kb.common;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class DistributedLockServiceTest {

    @Test
    void localFallbackEnforcesOwnershipAndTtlExpiration() {
        AtomicLong nowMs = new AtomicLong(1_000_000L);
        Clock clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(nowMs.get());
            }
        };
        DistributedLockService lock = new DistributedLockService(null, clock);

        assertThat(lock.tryLock("k1", "tokA", Duration.ofSeconds(5))).isTrue();
        assertThat(lock.isLocked("k1")).isTrue();
        // Contending token fails while active
        assertThat(lock.tryLock("k1", "tokB", Duration.ofSeconds(5))).isFalse();
        // Wrong token cannot release
        lock.unlock("k1", "tokB");
        assertThat(lock.isLocked("k1")).isTrue();

        // Renew extends TTL
        nowMs.addAndGet(4_000L);
        assertThat(lock.renew("k1", "tokA", Duration.ofSeconds(10))).isTrue();
        nowMs.addAndGet(5_000L);
        assertThat(lock.isLocked("k1")).isTrue();

        // Expire after renewed TTL
        nowMs.addAndGet(6_000L);
        assertThat(lock.isLocked("k1")).isFalse();
        assertThat(lock.tryLock("k1", "tokB", Duration.ofSeconds(5))).isTrue();
        lock.unlock("k1", "tokB");
        assertThat(lock.isLocked("k1")).isFalse();
    }

    @Test
    void delegatesToRedisAndFallsBackWhenRedisThrows() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("kb:lock:test"), eq("t1"), eq(Duration.ofSeconds(10)))).thenReturn(true);
        when(redis.hasKey("kb:lock:test")).thenReturn(true);
        when(redis.execute(any(RedisScript.class), eq(List.of("kb:lock:test")), eq("t1"))).thenReturn(1L);

        DistributedLockService lock = new DistributedLockService(redis);
        assertThat(lock.tryLock("kb:lock:test", "t1", Duration.ofSeconds(10))).isTrue();
        assertThat(lock.isLocked("kb:lock:test")).isTrue();
        lock.unlock("kb:lock:test", "t1");
        verify(redis).execute(any(RedisScript.class), anyList(), eq("t1"));

        // Redis outage degrades smoothly to local lock
        when(ops.setIfAbsent(eq("kb:lock:down"), any(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));
        assertThat(lock.tryLock("kb:lock:down", "t2", Duration.ofSeconds(10))).isTrue();
        assertThat(lock.tryLock("kb:lock:down", "t3", Duration.ofSeconds(10))).isFalse();
    }
}
