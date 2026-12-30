package com.kb.chat;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.kb.rag.model.Citation;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;

public final class ChatDtos {

    private ChatDtos() {
    }

    public record SessionRequest(
            @Size(max = 200) String title,
            List<Long> kbIds) {
    }

    public record SessionView(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            String title,
            @JsonSerialize(contentUsing = ToStringSerializer.class) List<Long> kbIds,
            String summary,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record MessageView(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            @JsonSerialize(using = ToStringSerializer.class) Long sessionId,
            String role,
            String content,
            String status,
            List<Citation> citations,
            String model,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            Long firstTokenMs,
            Long totalMs,
            String errorMsg,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record AskRequest(
            @NotBlank @Size(max = 4000) String question,
            /** Optional evaluation override: vector | hybrid | hybrid-rerank. Null uses the configured default. */
            String mode) {
    }

    public record CitationsEvent(
            @JsonSerialize(using = ToStringSerializer.class) Long messageId,
            List<Citation> citations,
            boolean refused,
            String refusalReason,
            String rewrittenQuery,
            List<String> keywords,
            String requestedMode,
            String effectiveMode,
            String evidenceMode,
            long retrievalMs) {
    }

    public record DeltaEvent(
            @JsonSerialize(using = ToStringSerializer.class) Long messageId,
            String delta) {
    }

    public record DoneEvent(
            @JsonSerialize(using = ToStringSerializer.class) Long messageId,
            String status,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            Long firstTokenMs,
            Long totalMs,
            boolean refused) {
    }

    public record ErrorEvent(
            @JsonSerialize(using = ToStringSerializer.class) Long messageId,
            String status,
            String message) {
    }

    public record CancelView(
            @JsonSerialize(using = ToStringSerializer.class) Long messageId,
            String status) {
    }

    public record EvalRequest(
            @NotBlank String question,
            @NotEmpty List<Long> kbIds,
            String mode,
            List<com.kb.rag.model.DialogueMessage> history) {
    }
}
