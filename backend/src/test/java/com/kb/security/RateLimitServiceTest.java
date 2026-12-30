package com.kb.security;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RateLimitServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void usesRedisLuaResultWhenAvailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenReturn(List.of(1L, 60L))
                .thenReturn(List.of(2L, 58L))
                .thenReturn(List.of(3L, 55L));

        RateLimitService service = new RateLimitService(redis);
        RateLimitService.Decision first = service.check("auth", "ip:1.2.3.4", 2, 60);
        RateLimitService.Decision second = service.check("auth", "ip:1.2.3.4", 2, 60);
        RateLimitService.Decision third = service.check("auth", "ip:1.2.3.4", 2, 60);

        assertThat(first.allowed()).isTrue();
        assertThat(first.remaining()).isEqualTo(1);
        assertThat(second.allowed()).isTrue();
        assertThat(second.remaining()).isZero();
        assertThat(third.allowed()).isFalse();
        assertThat(third.retryAfterSeconds()).isEqualTo(55);
    }

    @Test
    void fallsBackToInMemoryWindowWhenRedisThrowsAndResetsAfterWindow() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RuntimeException("redis down"));

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-30T10:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        RateLimitService service = new RateLimitService(redis, clock);
        assertThat(service.check("chat", "u:1", 2, 60).allowed()).isTrue();
        assertThat(service.check("chat", "u:1", 2, 60).allowed()).isTrue();
        RateLimitService.Decision blocked = service.check("chat", "u:1", 2, 60);
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.retryAfterSeconds()).isEqualTo(60);

        // Advance past the 60s window; counter should reset.
        now.set(Instant.parse("2026-12-30T10:01:01Z"));
        RateLimitService.Decision recovered = service.check("chat", "u:1", 2, 60);
        assertThat(recovered.allowed()).isTrue();
        assertThat(recovered.remaining()).isEqualTo(1);
    }
}
