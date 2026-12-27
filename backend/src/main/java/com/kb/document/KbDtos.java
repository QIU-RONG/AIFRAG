package com.kb.document;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;

public final class KbDtos {

    private KbDtos() {
    }

    public record CreateRequest(
            @NotBlank @Size(max = 120) String name,
            @Size(max = 500) String description) {
    }

    public record UpdateRequest(
            @NotBlank @Size(max = 120) String name,
            @Size(max = 500) String description) {
    }

    public record KbView(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            String name,
            String description,
            String embeddingModel,
            int embeddingDim,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
