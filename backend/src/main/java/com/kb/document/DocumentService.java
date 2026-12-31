package com.kb.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.KbDocument;
import com.kb.persistence.entity.KbDocumentChunk;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.security.OwnershipService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Service
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    public static final int STATUS_PENDING = 0;
    public static final int STATUS_PARSING = 1;
    public static final int STATUS_COMPLETED = 2;
    public static final int STATUS_FAILED = 3;

    private final OwnershipService ownershipService;
    private final KbDocumentMapper documentMapper;
    private final KbDocumentChunkMapper chunkMapper;
    private final FileValidator fileValidator;
    private final FileStorageService storage;
    private final DocumentTaskDispatcher dispatcher;
    private final KbProperties props;

    public DocumentService(OwnershipService ownershipService, KbDocumentMapper documentMapper,
                           KbDocumentChunkMapper chunkMapper, FileValidator fileValidator,
                           FileStorageService storage, DocumentTaskDispatcher dispatcher, KbProperties props) {
        this.ownershipService = ownershipService;
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
        this.fileValidator = fileValidator;
        this.storage = storage;
        this.dispatcher = dispatcher;
        this.props = props;
    }

    public List<DocumentDtos.DocumentView> list(Long userId, Long kbId) {
        ownershipService.requireKb(userId, kbId);
        return documentMapper.selectList(new LambdaQueryWrapper<KbDocument>()
                        .eq(KbDocument::getKbId, kbId)
                        .orderByDesc(KbDocument::getCreatedAt))
                .stream().map(this::toView).toList();
    }

    public DocumentDtos.UploadView upload(Long userId, Long kbId, MultipartFile file, boolean retryFailed) {
        ownershipService.requireKb(userId, kbId);
        if (file == null) {
            throw ApiException.badRequest("缺少上传文件");
        }
        String fileName = fileValidator.normalizeFileName(file.getOriginalFilename());
        String ext = fileValidator.requireAllowedExt(fileName);
        if (file.getSize() > storage.getMaxFileBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "文件超过大小限制");
        }
        FileStorageService.TempFile temp;
        try (InputStream in = file.getInputStream()) {
            temp = storage.writeTemp(in);
        } catch (IOException e) {
            throw new IllegalStateException("读取上传文件失败", e);
        }
        try {
            fileValidator.validateContent(ext, temp.path());
        } catch (IOException e) {
            storage.deleteQuietly(temp.path());
            throw new IllegalStateException("读取临时文件失败", e);
        } catch (RuntimeException e) {
            storage.deleteQuietly(temp.path());
            throw e;
        }

        // MD5 idempotency branch within the same knowledge base and active documents.
        KbDocument existing = documentMapper.selectActiveByKbAndMd5(kbId, temp.md5());
        if (existing != null) {
            storage.deleteQuietly(temp.path());
            return handleExisting(existing, retryFailed);
        }

        String contentType = fileValidator.contentType(ext);
        String storagePath;
        try {
            storagePath = storage.persist(temp, kbId, ext, contentType);
        } catch (RuntimeException e) {
            storage.deleteQuietly(temp.path());
            throw e;
        }

        OffsetDateTime now = OffsetDateTime.now();
        KbDocument doc = new KbDocument();
        doc.setId(IdWorker.getId());
        doc.setKbId(kbId);
        doc.setUserId(userId);
        doc.setFileName(fileName);
        doc.setFileExt(ext);
        doc.setContentType(contentType);
        doc.setFileSize(temp.size());
        doc.setFileMd5(temp.md5());
        doc.setStoragePath(storagePath);
        doc.setParseStatus(STATUS_PENDING);
        doc.setRetryCount(0);
        doc.setChunkCount(0);
        doc.setTaskUpdatedAt(now);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        doc.setDeleted(0);
        try {
            documentMapper.insert(doc);
        } catch (DuplicateKeyException e) {
            // Concurrent upload of the same content won the unique index race.
            storage.deleteQuietly(storagePath);
            KbDocument winner = documentMapper.selectActiveByKbAndMd5(kbId, temp.md5());
            if (winner == null) {
                throw ApiException.conflict("文档上传冲突，请重试");
            }
            return handleExisting(winner, retryFailed);
        } catch (RuntimeException e) {
            storage.deleteQuietly(storagePath);
            throw e;
        }

        dispatcher.submit(doc.getId());
        return new DocumentDtos.UploadView(toView(doc), false, "created", "上传成功，已进入解析队列");
    }

    private DocumentDtos.UploadView handleExisting(KbDocument existing, boolean retryFailed) {
        int status = existing.getParseStatus() == null ? STATUS_PENDING : existing.getParseStatus();
        if (status == STATUS_FAILED && retryFailed) {
            OffsetDateTime now = OffsetDateTime.now();
            int updated = documentMapper.resetFailedForRetry(existing.getId(), now);
            if (updated > 0) {
                existing.setParseStatus(STATUS_PENDING);
                existing.setRetryCount(0);
                existing.setErrorMsg(null);
                existing.setTaskUpdatedAt(now);
                dispatcher.submit(existing.getId());
                return new DocumentDtos.UploadView(toView(existing), true, "retried", "内容已存在，失败任务已重置并重新入队");
            }
            KbDocument latest = documentMapper.selectById(existing.getId());
            if (latest == null) {
                throw ApiException.notFound("文档不存在");
            }
            return existingView(latest);
        }
        return existingView(existing);
    }

    private DocumentDtos.UploadView existingView(KbDocument existing) {
        int status = existing.getParseStatus() == null ? STATUS_PENDING : existing.getParseStatus();
        String action;
        String message;
        switch (status) {
            case STATUS_COMPLETED -> {
                action = "existing_completed";
                message = "内容已存在且解析完成，直接返回已有文档";
            }
            case STATUS_PENDING, STATUS_PARSING -> {
                action = "in_progress";
                message = "内容已存在，任务正在进行中";
            }
            case STATUS_FAILED -> {
                action = "failed_requires_retry";
                message = "内容已存在但解析失败，请显式重试";
            }
            default -> {
                action = "in_progress";
                message = "内容已存在";
            }
        }
        return new DocumentDtos.UploadView(toView(existing), true, action, message);
    }

    public DocumentDtos.UploadView retry(Long userId, Long documentId) {
        KbDocument doc = ownershipService.requireDocument(userId, documentId);
        int status = doc.getParseStatus() == null ? STATUS_PENDING : doc.getParseStatus();
        if (status == STATUS_PARSING) {
            throw ApiException.conflict("文档正在解析中，不能重复重试");
        }
        if (status == STATUS_COMPLETED) {
            throw ApiException.badRequest("文档已解析完成，如需重建请使用重新解析");
        }
        if (status == STATUS_PENDING) {
            dispatcher.submit(doc.getId());
            return new DocumentDtos.UploadView(toView(doc), true, "in_progress", "文档已在解析队列中");
        }
        OffsetDateTime now = OffsetDateTime.now();
        int updated = documentMapper.resetFailedForRetry(doc.getId(), now);
        if (updated == 0) {
            KbDocument latest = documentMapper.selectById(doc.getId());
            if (latest == null) {
                throw ApiException.notFound("文档不存在");
            }
            return existingView(latest);
        }
        doc.setParseStatus(STATUS_PENDING);
        doc.setRetryCount(0);
        doc.setErrorMsg(null);
        doc.setTaskUpdatedAt(now);
        dispatcher.submit(doc.getId());
        return new DocumentDtos.UploadView(toView(doc), true, "retried", "失败任务已重置并重新入队");
    }

    public DocumentDtos.UploadView reparse(Long userId, Long documentId) {
        KbDocument doc = ownershipService.requireDocument(userId, documentId);
        int status = doc.getParseStatus() == null ? STATUS_PENDING : doc.getParseStatus();
        if (status == STATUS_PARSING) {
            throw ApiException.conflict("文档正在解析中，不能重新解析");
        }
        OffsetDateTime now = OffsetDateTime.now();
        int updated = documentMapper.resetForReparse(doc.getId(), now);
        if (updated == 0) {
            KbDocument latest = documentMapper.selectById(doc.getId());
            if (latest == null) {
                throw ApiException.notFound("文档不存在");
            }
            throw ApiException.conflict("文档状态已变化，请刷新后重试");
        }
        doc.setParseStatus(STATUS_PENDING);
        doc.setRetryCount(0);
        doc.setErrorMsg(null);
        doc.setTaskUpdatedAt(now);
        dispatcher.submit(doc.getId());
        return new DocumentDtos.UploadView(toView(doc), true, "reparse_queued", "已重新加入解析队列");
    }

    @Transactional
    public void delete(Long userId, Long documentId) {
        ownershipService.requireDocument(userId, documentId);
        KbDocument locked = documentMapper.selectByIdForUpdate(documentId);
        if (locked == null || (locked.getDeleted() != null && locked.getDeleted() != 0)) {
            return;
        }
        String storagePath = locked.getStoragePath();
        chunkMapper.deleteByDocId(documentId);
        int updated = documentMapper.softDelete(documentId, OffsetDateTime.now());
        if (updated == 0) {
            throw new IllegalStateException("删除文档状态失败");
        }
        // The citation snapshots in chat history stay untouched; only the file and vectors go.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    storage.deleteQuietly(storagePath);
                }
            });
        } else {
            storage.deleteQuietly(storagePath);
        }
    }

    public DocumentDtos.ChunkDetailView getChunkDetail(Long userId, Long chunkId) {
        if (chunkId == null) {
            throw ApiException.badRequest("chunkId 不能为空");
        }
        KbDocumentChunk chunk = chunkMapper.selectDetailById(chunkId);
        if (chunk == null || chunk.getDocId() == null) {
            throw ApiException.notFound("切片不存在");
        }
        KbDocument doc = ownershipService.requireDocument(userId, chunk.getDocId());
        return new DocumentDtos.ChunkDetailView(
                chunk.getId(),
                doc.getId(),
                doc.getKbId(),
                doc.getFileName(),
                chunk.getChunkType() == null ? 0 : chunk.getChunkType(),
                extractHeadingPath(chunk.getMetadata()),
                chunk.getContent() == null ? "" : chunk.getContent(),
                chunk.getTokenCount() == null ? 0 : chunk.getTokenCount());
    }

    public DocumentDtos.DocumentChunksView listChunks(Long userId, Long documentId) {
        KbDocument doc = ownershipService.requireDocument(userId, documentId);
        List<KbDocumentChunk> rows = chunkMapper.selectOverviewByDocId(documentId);
        int parentCount = 0;
        int childCount = 0;
        int parentTokens = 0;
        int allTokens = 0;
        List<DocumentDtos.ChunkSummaryView> views = new ArrayList<>(rows.size());
        for (KbDocumentChunk chunk : rows) {
            int type = chunk.getChunkType() == null ? 0 : chunk.getChunkType();
            int tokens = chunk.getTokenCount() == null ? 0 : chunk.getTokenCount();
            allTokens += tokens;
            if (type == 0) {
                parentCount++;
                parentTokens += tokens;
            } else {
                childCount++;
            }
            views.add(new DocumentDtos.ChunkSummaryView(
                    chunk.getId(),
                    chunk.getParentChunkId(),
                    type,
                    chunk.getChunkIndex() == null ? 0 : chunk.getChunkIndex(),
                    extractHeadingPath(chunk.getMetadata()),
                    chunk.getContent() == null ? "" : chunk.getContent(),
                    tokens));
        }
        return new DocumentDtos.DocumentChunksView(
                doc.getId(),
                doc.getKbId(),
                doc.getFileName(),
                doc.getParseStatus() == null ? 0 : doc.getParseStatus(),
                parentCount,
                childCount,
                parentCount > 0 ? parentTokens : allTokens,
                views);
    }

    private List<String> extractHeadingPath(JsonNode metadata) {
        if (metadata == null) {
            return List.of();
        }
        JsonNode node = metadata.get("headingPath");
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> path = new ArrayList<>();
        for (JsonNode item : node) {
            if (item.isTextual()) {
                path.add(item.asText());
            }
        }
        return path;
    }

    public DocumentDtos.DocumentView toView(KbDocument doc) {
        return new DocumentDtos.DocumentView(
                doc.getId(),
                doc.getKbId(),
                doc.getFileName(),
                doc.getFileExt(),
                doc.getFileSize() == null ? 0 : doc.getFileSize(),
                doc.getFileMd5(),
                doc.getParseStatus() == null ? 0 : doc.getParseStatus(),
                doc.getRetryCount() == null ? 0 : doc.getRetryCount(),
                doc.getErrorMsg(),
                doc.getChunkCount() == null ? 0 : doc.getChunkCount(),
                doc.getTaskUpdatedAt(),
                doc.getCreatedAt(),
                doc.getUpdatedAt());
    }
}
