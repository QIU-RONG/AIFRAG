package com.kb.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

@Data
@TableName("kb_document")
public class KbDocument {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long kbId;
    private Long userId;
    private String fileName;
    private String fileExt;
    private String contentType;
    private Long fileSize;
    private String fileMd5;
    private String storagePath;
    private Integer parseStatus;
    private Integer retryCount;
    private String errorMsg;
    private Integer chunkCount;
    private OffsetDateTime taskUpdatedAt;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
    @TableLogic
    private Integer deleted;
}
