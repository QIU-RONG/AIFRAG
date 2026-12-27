package com.kb.security;

import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    @Test
    void issuesAndParsesTokenWithIdentity() {
        KbProperties props = new KbProperties();
        props.getAuth().setJwtSecret("a-very-long-test-secret-that-is-over-32-bytes");
        JwtService service = new JwtService(props);
        String token = service.issue(1234567890123456789L, "alice");
        AuthUser user = service.parse(token);
        assertThat(user.userId()).isEqualTo(1234567890123456789L);
        assertThat(user.username()).isEqualTo("alice");
        assertThat(service.getTtlSeconds()).isEqualTo(24 * 3600);
    }

    @Test
    void rejectsTamperedTokensAndWeakSecrets() {
        KbProperties props = new KbProperties();
        props.getAuth().setJwtSecret("a-very-long-test-secret-that-is-over-32-bytes");
        JwtService service = new JwtService(props);
        String token = service.issue(1L, "alice");
        assertThatThrownBy(() -> service.parse(token + "x")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.parse("not-a-jwt")).isInstanceOf(ApiException.class);

        KbProperties weak = new KbProperties();
        weak.getAuth().setJwtSecret("short");
        assertThatThrownBy(() -> new JwtService(weak)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void ephemeralSecretIsRandomAndStillProducesValidTokens() {
        KbProperties props = new KbProperties();
        JwtService first = new JwtService(props);
        JwtService second = new JwtService(new KbProperties());
        String token = first.issue(7L, "alice");
        assertThat(first.parse(token).userId()).isEqualTo(7L);
        // A different process key must not accept the token.
        assertThatThrownBy(() -> second.parse(token)).isInstanceOf(ApiException.class);
    }
}
