package com.kb.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.config.KbProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Per-endpoint rate limiting filter placed after JwtAuthFilter so authenticated
 * routes are keyed by userId while public auth endpoints are keyed by client IP.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Pattern UPLOAD_PATH = Pattern.compile("^/api/kbs/[^/]+/documents/?$");
    private static final Pattern CHAT_STREAM_PATH = Pattern.compile("^/api/chat/sessions/[^/]+/messages/stream/?$");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RateLimitService rateLimitService;
    private final KbProperties props;

    public RateLimitFilter(RateLimitService rateLimitService, KbProperties props) {
        this.rateLimitService = rateLimitService;
        this.props = props;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        // Avoid double-charging SSE async dispatches.
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        KbProperties.Security.RateLimit cfg = props.getSecurity().getRateLimit();
        if (!cfg.isEnabled() || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }

        Rule rule = resolveRule(request, cfg);
        RateLimitService.Decision decision = rateLimitService.check(
                rule.bucket(), rule.subject(), rule.limit(), cfg.getWindowSeconds());
        response.setHeader("X-RateLimit-Limit", String.valueOf(decision.limit()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));

        if (!decision.allowed()) {
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", 429);
            body.put("message", "请求过于频繁，请 " + decision.retryAfterSeconds() + " 秒后再试");
            body.put("data", null);
            response.getWriter().write(MAPPER.writeValueAsString(body));
            return;
        }

        chain.doFilter(request, response);
    }

    private Rule resolveRule(HttpServletRequest request, KbProperties.Security.RateLimit cfg) {
        String method = request.getMethod();
        String uri = request.getRequestURI();
        String ip = clientIp(request, cfg.isTrustProxyHeaders());
        AuthUser user = UserContext.get();
        String subject = user != null ? "u:" + user.userId() : "ip:" + ip;

        if ("POST".equalsIgnoreCase(method) && ("/api/auth/login".equals(uri) || "/api/auth/register".equals(uri))) {
            return new Rule("auth", "ip:" + ip, cfg.getAuthPerMinute());
        }
        if ("POST".equalsIgnoreCase(method) && CHAT_STREAM_PATH.matcher(uri).matches()) {
            return new Rule("chat", subject, cfg.getChatPerMinute());
        }
        if ("POST".equalsIgnoreCase(method) && UPLOAD_PATH.matcher(uri).matches()) {
            return new Rule("upload", subject, cfg.getUploadPerMinute());
        }
        return new Rule("general", subject, cfg.getGeneralPerMinute());
    }

    String clientIp(HttpServletRequest request, boolean trustProxyHeaders) {
        String raw = null;
        if (trustProxyHeaders) {
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                int comma = xff.indexOf(',');
                raw = (comma >= 0 ? xff.substring(0, comma) : xff).trim();
            } else {
                String realIp = request.getHeader("X-Real-IP");
                if (realIp != null && !realIp.isBlank()) {
                    raw = realIp.trim();
                }
            }
        }
        if (raw == null || raw.isBlank()) {
            raw = request.getRemoteAddr();
        }
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        String sanitized = raw.replaceAll("[^0-9a-fA-F:.,_-]", "");
        if (sanitized.isEmpty()) {
            return "unknown";
        }
        return sanitized.length() > 64 ? sanitized.substring(0, 64) : sanitized;
    }

    private record Rule(String bucket, String subject, int limit) {
    }
}
