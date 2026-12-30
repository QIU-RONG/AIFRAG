package com.kb.security;

import com.kb.config.KbProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityFiltersTest {

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void securityHeadersFilterSetsBaselineHeaders() throws Exception {
        SecurityHeadersFilter filter = new SecurityHeadersFilter();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/kbs");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, new MockFilterChain());

        assertThat(res.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(res.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(res.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(res.getHeader("Permissions-Policy")).contains("camera=()");
    }

    @Test
    void rateLimitFilterEnforcesPerBucketLimitsAndReturns429Json() throws Exception {
        KbProperties props = new KbProperties();
        props.getSecurity().getRateLimit().setAuthPerMinute(2);
        props.getSecurity().getRateLimit().setChatPerMinute(1);
        RateLimitService service = new RateLimitService(null);
        RateLimitFilter filter = new RateLimitFilter(service, props);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
            req.setRemoteAddr("10.0.0.1");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getStatus()).isEqualTo(200);
            assertThat(res.getHeader("X-RateLimit-Limit")).isEqualTo("2");
        }

        // Third login attempt from same IP should be blocked with 429 JSON.
        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/auth/login");
        blockedReq.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();
        filter.doFilter(blockedReq, blockedRes, new MockFilterChain());
        assertThat(blockedRes.getStatus()).isEqualTo(429);
        assertThat(blockedRes.getHeader("Retry-After")).isNotBlank();
        assertThat(blockedRes.getContentAsString(StandardCharsets.UTF_8)).contains("\"code\":429");

        // Authenticated chat stream is bucketed per userId, separate from auth/IP.
        UserContext.set(new AuthUser(42L, "alice"));
        MockHttpServletRequest chat1 = new MockHttpServletRequest("POST", "/api/chat/sessions/100/messages/stream");
        chat1.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse chatRes1 = new MockHttpServletResponse();
        filter.doFilter(chat1, chatRes1, new MockFilterChain());
        assertThat(chatRes1.getStatus()).isEqualTo(200);

        MockHttpServletRequest chat2 = new MockHttpServletRequest("POST", "/api/chat/sessions/100/messages/stream");
        chat2.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse chatRes2 = new MockHttpServletResponse();
        filter.doFilter(chat2, chatRes2, new MockFilterChain());
        assertThat(chatRes2.getStatus()).isEqualTo(429);
    }

    @Test
    void ignoresSpoofedForwardedForUnlessProxyHeadersAreTrusted() {
        KbProperties props = new KbProperties();
        RateLimitFilter filter = new RateLimitFilter(new RateLimitService(null), props);

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
        req.setRemoteAddr("192.168.1.9");
        req.addHeader("X-Forwarded-For", "8.8.8.8, 10.0.0.1");

        assertThat(filter.clientIp(req, false)).isEqualTo("192.168.1.9");
        assertThat(filter.clientIp(req, true)).isEqualTo("8.8.8.8");
    }
}
