package com.kb.security;

import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Date;

@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    private final SecretKey key;
    private final long ttlSeconds;
    private final String issuer;

    public JwtService(KbProperties props) {
        String configured = props.getAuth().getJwtSecret();
        byte[] secret;
        if (configured == null || configured.isBlank()) {
            // Never ship a known fallback signing key. A random per-process key keeps
            // local development usable while making token forgery impossible; tokens
            // become invalid after restart, so deployments should set KB_JWT_SECRET.
            secret = new byte[48];
            new SecureRandom().nextBytes(secret);
            log.warn("KB_JWT_SECRET is not set; generated an ephemeral signing key for this process. "
                    + "Tokens will be invalid after restart. Set KB_JWT_SECRET (>= 32 bytes) in production.");
        } else {
            secret = configured.getBytes(StandardCharsets.UTF_8);
            if (secret.length < 32) {
                throw new IllegalStateException("kb.auth.jwt-secret must be at least 32 bytes");
            }
        }
        this.key = Keys.hmacShaKeyFor(secret);
        this.ttlSeconds = props.getAuth().getTokenTtlHours() * 3600;
        this.issuer = props.getAuth().getIssuer();
    }

    public long getTtlSeconds() {
        return ttlSeconds;
    }

    public String issue(Long userId, String username) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("username", username)
                .issuer(issuer)
                .issuedAt(new Date(now))
                .expiration(new Date(now + ttlSeconds * 1000))
                .signWith(key)
                .compact();
    }

    public AuthUser parse(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .requireIssuer(issuer)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            return new AuthUser(Long.valueOf(claims.getSubject()), claims.get("username", String.class));
        } catch (JwtException | IllegalArgumentException e) {
            throw ApiException.unauthorized("未登录或登录已过期");
        }
    }
}
