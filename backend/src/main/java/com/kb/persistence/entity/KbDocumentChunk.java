package com.kb.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.JsonNode;
import com.kb.persistence.typehandler.JsonNodeTypeHandler;
import com.kb.persistence.typehandler.PgVectorTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;

@Data
@TableName(value = "kb_document_chunk", autoResultMap = true)
public class KbDocumentChunk {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long kbId;
    private Long docId;
    private Long parentChunkId;
    private Integer chunkType;
    private Integer chunkIndex;
    private Integer tokenCount;
    private String content;
    @TableField(typeHandler = JsonNodeTypeHandler.class)
    private JsonNode metadata;
    @TableField(typeHandler = PgVectorTypeHandler.class)
    private float[] embedding;
    private OffsetDateTime createdAt;
}
