package com.kb.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.JsonNode;
import com.kb.persistence.typehandler.JsonNodeTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;

@Data
@TableName(value = "chat_message", autoResultMap = true)
public class ChatMessage {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long userId;
    private String role;
    private String content;
    private String status;
    @TableField(typeHandler = JsonNodeTypeHandler.class)
    private JsonNode citations;
    private String model;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private Long firstTokenMs;
    private Long totalMs;
    private String errorMsg;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
