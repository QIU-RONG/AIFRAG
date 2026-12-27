package com.kb.document;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import java.time.OffsetDateTime;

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
}
