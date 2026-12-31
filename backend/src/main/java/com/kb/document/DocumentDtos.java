package com.kb.document;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import java.time.OffsetDateTime;
import java.util.List;

public final class DocumentDtos {

    private DocumentDtos() {
    }

    public record DocumentView(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            @JsonSerialize(using = ToStringSerializer.class) Long kbId,
            String fileName,
            String fileExt,
            long fileSize,
            String fileMd5,
            int parseStatus,
            int retryCount,
            String errorMsg,
            int chunkCount,
            OffsetDateTime taskUpdatedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record UploadView(DocumentView document, boolean deduped, String action, String message) {
    }

    public record ChunkDetailView(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            @JsonSerialize(using = ToStringSerializer.class) Long docId,
            @JsonSerialize(using = ToStringSerializer.class) Long kbId,
            String docName,
            int chunkType,
            List<String> headingPath,
            String content,
            int tokenCount) {
    }

    public record ChunkSummaryView(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            @JsonSerialize(using = ToStringSerializer.class) Long parentChunkId,
            int chunkType,
            int chunkIndex,
            List<String> headingPath,
            String content,
            int tokenCount) {
    }

    public record DocumentChunksView(
            @JsonSerialize(using = ToStringSerializer.class) Long docId,
            @JsonSerialize(using = ToStringSerializer.class) Long kbId,
            String fileName,
            int parseStatus,
            int parentCount,
            int childCount,
            int totalTokens,
            List<ChunkSummaryView> chunks) {
    }
}
