package com.kb.document;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kb.common.KbMetrics;
import com.kb.config.KbProperties;
import com.kb.document.storage.ObjectStorageBackend;
import com.kb.persistence.entity.KbDocument;
import com.kb.persistence.entity.KbDocumentChunk;
import com.kb.persistence.entity.KbSpace;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.persistence.mapper.KbSpaceMapper;
import com.kb.rag.EmbeddingService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Parses, chunks, embeds and persists one document. The database state machine
 * guarantees that only one worker can process a document at a time.
 */
@Service
public class DocumentProcessingService {

    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingService.class);
    private static final int INSERT_BATCH_SIZE = 100;

    private final KbDocumentMapper documentMapper;
    private final KbDocumentChunkMapper chunkMapper;
    private final KbSpaceMapper kbSpaceMapper;
    private final DocumentTextExtractor textExtractor;
    private final DocumentChunker chunker;
    private final FileStorageService fileStorageService;
    private final EmbeddingService embeddingService;
    private final ObjectMapper objectMapper;
    private final KbProperties props;
    private final TransactionTemplate transactionTemplate;
    private final KbMetrics metrics;
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "doc-task-heartbeat");
        t.setDaemon(true);
        return t;
    });

    public DocumentProcessingService(KbDocumentMapper documentMapper, KbDocumentChunkMapper chunkMapper,
                                     KbSpaceMapper kbSpaceMapper, DocumentTextExtractor textExtractor,
                                     DocumentChunker chunker, FileStorageService fileStorageService,
                                     EmbeddingService embeddingService, ObjectMapper objectMapper,
                                     KbProperties props, PlatformTransactionManager transactionManager) {
        this(documentMapper, chunkMapper, kbSpaceMapper, textExtractor, chunker, fileStorageService,
                embeddingService, objectMapper, props, transactionManager, KbMetrics.noop());
    }

    @Autowired
    public DocumentProcessingService(KbDocumentMapper documentMapper, KbDocumentChunkMapper chunkMapper,
                                     KbSpaceMapper kbSpaceMapper, DocumentTextExtractor textExtractor,
                                     DocumentChunker chunker, FileStorageService fileStorageService,
                                     EmbeddingService embeddingService, ObjectMapper objectMapper,
                                     KbProperties props, PlatformTransactionManager transactionManager,
                                     KbMetrics metrics) {
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
        this.kbSpaceMapper = kbSpaceMapper;
        this.textExtractor = textExtractor;
        this.chunker = chunker;
        this.fileStorageService = fileStorageService;
        this.embeddingService = embeddingService;
        this.objectMapper = objectMapper;
        this.props = props;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.metrics = metrics == null ? KbMetrics.noop() : metrics;
    }

    public void process(Long docId) {
        OffsetDateTime claimedAt = OffsetDateTime.now();
        // Conditional update is the claim: pending -> parsing. Concurrent workers lose here.
        if (documentMapper.claimForParse(docId, claimedAt) == 0) {
            return;
        }
        KbDocument doc = documentMapper.selectById(docId);
        if (doc == null) {
            return;
        }
        ScheduledFuture<?> heartbeat = startTaskHeartbeat(docId);
        long start = System.currentTimeMillis();
        try {
            KbSpace kb = kbSpaceMapper.selectById(doc.getKbId());
            if (kb == null) {
                throw new IllegalStateException("所属知识库不存在");
            }
            KbProperties.Ai ai = props.getAi();
            if (!Objects.equals(kb.getEmbeddingModel(), ai.getEmbeddingModel())
                    || !Objects.equals(kb.getEmbeddingDim(), ai.getEmbeddingDim())) {
                throw new IllegalStateException("知识库向量模型与当前配置不一致，请重建该知识库的向量");
            }
            List<DocumentChunker.Section> sections;
            try (ObjectStorageBackend.ReadableObject readable = fileStorageService.openForRead(doc.getStoragePath())) {
                sections = textExtractor.extract(doc.getFileExt(), readable.path());
            }
            List<DocumentChunker.ParentDraft> parents = chunker.chunkSections(sections);
            if (parents.isEmpty()) {
                throw new IllegalStateException("文档没有可索引的文本内容");
            }

            OffsetDateTime now = OffsetDateTime.now();
            List<KbDocumentChunk> chunks = new ArrayList<>();
            List<String> childTexts = new ArrayList<>();
            int chunkIndex = 0;
            int parentOrdinal = 0;
            for (DocumentChunker.ParentDraft parent : parents) {
                KbDocumentChunk parentEntity = new KbDocumentChunk();
                parentEntity.setId(IdWorker.getId());
                parentEntity.setKbId(doc.getKbId());
                parentEntity.setDocId(docId);
                parentEntity.setParentChunkId(null);
                parentEntity.setChunkType(0);
                parentEntity.setChunkIndex(chunkIndex++);
                parentEntity.setTokenCount(parent.tokenCount());
                parentEntity.setContent(parent.content());
                parentEntity.setMetadata(metadata(parent.headingPath(), "parent", doc.getFileExt(), parentOrdinal));
                parentEntity.setCreatedAt(now);
                chunks.add(parentEntity);

                for (DocumentChunker.ChildDraft child : parent.children()) {
                    KbDocumentChunk childEntity = new KbDocumentChunk();
                    childEntity.setId(IdWorker.getId());
                    childEntity.setKbId(doc.getKbId());
                    childEntity.setDocId(docId);
                    childEntity.setParentChunkId(parentEntity.getId());
                    childEntity.setChunkType(1);
                    childEntity.setChunkIndex(chunkIndex++);
                    childEntity.setTokenCount(child.tokenCount());
                    childEntity.setContent(child.content());
                    childEntity.setMetadata(metadata(child.headingPath(), "child", doc.getFileExt(), parentOrdinal));
                    childEntity.setCreatedAt(now);
                    chunks.add(childEntity);
                    childTexts.add(child.content());
                }
                parentOrdinal++;
            }

            // External embedding calls happen outside the database transaction.
            List<float[]> vectors = embeddingService.embedDocuments(childTexts, kb.getEmbeddingDim());
            int vectorIndex = 0;
            for (KbDocumentChunk chunk : chunks) {
                if (chunk.getChunkType() == 1) {
                    chunk.setEmbedding(vectors.get(vectorIndex++));
                }
            }

            // One transaction: replace old chunks and flip status to completed.
            Boolean completed = transactionTemplate.execute(status -> {
                KbDocument locked = documentMapper.selectByIdForUpdate(docId);
                if (locked == null || (locked.getDeleted() != null && locked.getDeleted() != 0)) {
                    // Document was deleted while we were embedding; leave no orphan chunks.
                    chunkMapper.deleteByDocId(docId);
                    return false;
                }
                if (locked.getParseStatus() == null || locked.getParseStatus() != 1) {
                    throw new IllegalStateException("文档状态已变化，终止写入");
                }
                chunkMapper.deleteByDocId(docId);
                for (int from = 0; from < chunks.size(); from += INSERT_BATCH_SIZE) {
                    chunkMapper.insertBatch(chunks.subList(from, Math.min(chunks.size(), from + INSERT_BATCH_SIZE)));
                }
                int updated = documentMapper.markCompleted(docId, chunks.size(), OffsetDateTime.now());
                if (updated == 0) {
                    throw new IllegalStateException("文档状态已变化，回滚写入");
                }
                return true;
            });
            if (Boolean.TRUE.equals(completed)) {
                metrics.recordDocumentParse(doc.getFileExt(), true, chunks.size(), System.currentTimeMillis() - start);
            }
        } catch (Exception e) {
            metrics.recordDocumentParse(doc.getFileExt(), false, 0, System.currentTimeMillis() - start);
            boolean interrupted = Thread.interrupted();
            String message = (interrupted ? "解析任务被中断或超时: " : "") + rootMessage(e);
            if (message.length() > 1000) {
                message = message.substring(0, 1000);
            }
            log.error("Document {} processing failed: {}", docId, message, e);
            try {
                documentMapper.markFailed(docId, message, OffsetDateTime.now());
            } catch (Exception markError) {
                log.error("Failed to mark document {} as failed", docId, markError);
            }
        } finally {
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
        }
    }

    /**
     * While a worker is actively processing, refresh task_updated_at every third
     * of the stale timeout so the recovery scanner never treats a live task as
     * stale. The heartbeat stops after the worker timeout, letting recovery take
     * over a genuinely wedged worker.
     */
    private ScheduledFuture<?> startTaskHeartbeat(Long docId) {
        try {
            KbProperties.Document cfg = props.getDocument();
            long intervalSeconds = Math.max(1, cfg.getStaleTaskTimeoutSeconds() / 3L);
            long deadline = System.currentTimeMillis() + Math.max(1, cfg.getWorkerTimeoutSeconds()) * 1000L;
            return heartbeatScheduler.scheduleAtFixedRate(() -> {
                if (System.currentTimeMillis() > deadline) {
                    return;
                }
                try {
                    documentMapper.touchTask(docId, OffsetDateTime.now());
                } catch (Exception e) {
                    log.debug("Document {} heartbeat failed: {}", docId, e.toString());
                }
            }, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.debug("Could not schedule heartbeat for document {}: {}", docId, e.toString());
            return null;
        }
    }

    @PreDestroy
    public void shutdown() {
        heartbeatScheduler.shutdownNow();
    }

    private JsonNode metadata(List<String> headingPath, String chunkType, String fileExt, int parentIndex) {
        ObjectNode node = objectMapper.createObjectNode();
        ArrayNode path = node.putArray("headingPath");
        if (headingPath != null) {
            headingPath.forEach(path::add);
        }
        node.put("chunkType", chunkType);
        node.put("fileExt", fileExt);
        node.put("parentIndex", parentIndex);
        return node;
    }

    private String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String message = t.getMessage();
        if (message == null || message.isBlank()) {
            return t.getClass().getSimpleName();
        }
        return message;
    }
}
