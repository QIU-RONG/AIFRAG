package com.kb.security;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @NotBlank @Size(min = 3, max = 32)
            @Pattern(regexp = "[A-Za-z0-9_.-]+", message = "只能包含字母、数字、下划线、点和连字符")
            String username,
            @NotBlank @Size(min = 6, max = 64) String password,
            @Size(max = 64) String displayName) {
    }

    public record LoginRequest(
            @NotBlank @Size(max = 32) String username,
            @NotBlank @Size(max = 64) String password) {
    }

    public record UserView(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            String username,
            String displayName) {
    }

    public record AuthView(String token, long expiresInSeconds, UserView user) {
    }
}
