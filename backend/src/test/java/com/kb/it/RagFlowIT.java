package com.kb.it;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.chat.ChatDtos;
import com.kb.chat.ChatService;
import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import com.kb.document.DocumentDtos;
import com.kb.document.DocumentRecoveryService;
import com.kb.document.DocumentService;
import com.kb.document.FileStorageService;
import com.kb.document.KbDtos;
import com.kb.document.KbService;
import com.kb.persistence.entity.ChatMessage;
import com.kb.persistence.entity.KbDocument;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.rag.RagService;
import com.kb.rag.model.Citation;
import com.kb.rag.model.RetrievalOutcome;
import com.kb.security.AuthDtos;
import com.kb.security.AuthService;
import com.kb.security.OwnershipService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration flow test. Requires PostgreSQL + pgvector, Redis and the configured
 * chat/embedding endpoints (local Ollama by default). Run with: mvn verify
 */
@SpringBootTest
class RagFlowIT {

    @Autowired
    AuthService authService;
    @Autowired
    KbService kbService;
    @Autowired
    DocumentService documentService;
    @Autowired
    RagService ragService;
    @Autowired
    DocumentRecoveryService recoveryService;
    @Autowired
    FileStorageService storage;
    @Autowired
    KbDocumentMapper documentMapper;
    @Autowired
    KbDocumentChunkMapper chunkMapper;
    @Autowired
    ChatMessageMapper messageMapper;
    @Autowired
    ChatService chatService;
    @Autowired
    OwnershipService ownershipService;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    KbProperties props;

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private Long register(String prefix) {
        var view = authService.register(new AuthDtos.RegisterRequest(prefix + "_" + suffix(), "testpass123", "IT"));
        return view.user().id();
    }

    private DocumentDtos.DocumentView waitForTerminal(Long userId, Long kbId, Long docId) throws InterruptedException {
        DocumentDtos.DocumentView last = null;
        for (int i = 0; i < 120; i++) {
            List<DocumentDtos.DocumentView> docs = documentService.list(userId, kbId);
            last = docs.stream().filter(d -> d.id().equals(docId)).findFirst().orElse(null);
            if (last != null && (last.parseStatus() == 2 || last.parseStatus() == 3)) {
                return last;
            }
            Thread.sleep(500);
        }
        return last;
    }

    private void cleanup(Long userId, Long kbId, List<Long> docIds, List<String> storagePaths,
                         Long sessionId, Long messageId) {
        if (messageId != null) jdbc.update("DELETE FROM chat_message WHERE id = ?", messageId);
        if (sessionId != null) jdbc.update("DELETE FROM chat_session WHERE id = ?", sessionId);
        for (Long docId : docIds) {
            jdbc.update("DELETE FROM kb_document_chunk WHERE doc_id = ?", docId);
            jdbc.update("DELETE FROM kb_document WHERE id = ?", docId);
        }
        if (kbId != null) {
            // Soft-deleted documents still reference the knowledge base.
            jdbc.update("DELETE FROM kb_document_chunk WHERE doc_id IN (SELECT id FROM kb_document WHERE kb_id = ?)", kbId);
            jdbc.update("DELETE FROM kb_document WHERE kb_id = ?", kbId);
        }
        for (String path : storagePaths) storage.deleteQuietly(path);
        if (kbId != null) jdbc.update("DELETE FROM kb_space WHERE id = ?", kbId);
        if (userId != null) jdbc.update("DELETE FROM sys_user WHERE id = ?", userId);
    }

    @Test
    void uploadDedupeRetrieveCitationSnapshotAndDeleteFlow() throws Exception {
        Long userId = register("it_user");
        Long otherUserId = register("it_other");
        Long kbId = null;
        Long sessionId = null;
        Long messageId = null;
        java.util.ArrayList<Long> docIds = new java.util.ArrayList<>();
        java.util.ArrayList<String> paths = new java.util.ArrayList<>();
        try {
            KbDtos.KbView kb = kbService.create(userId, new KbDtos.CreateRequest("IT知识库 " + suffix(), "集成测试"));
            kbId = kb.id();

            String md = """
                    # 部署排障

                    ## 错误码
                    ERR_IT_FLOW_4021 表示 Embedding 服务返回 HTTP 429，需要做有限次数的指数退避重试。

                    ## 端口
                    网关默认监听 8080 端口，健康检查路径为 /actuator/health。
                    """;
            byte[] bytes = md.getBytes(StandardCharsets.UTF_8);
            MockMultipartFile file = new MockMultipartFile("file", "it-flow.md", "text/markdown", bytes);
            DocumentDtos.UploadView uploaded = documentService.upload(userId, kbId, file, false);
            Long docId = uploaded.document().id();
            docIds.add(docId);
            assertThat(uploaded.action()).isEqualTo("created");
            DocumentDtos.DocumentView doc = waitForTerminal(userId, kbId, docId);
            assertThat(doc).isNotNull();
            assertThat(doc.parseStatus()).as("error: %s", doc == null ? "" : doc.errorMsg()).isEqualTo(2);
            assertThat(doc.chunkCount()).isGreaterThanOrEqualTo(3);
            assertThat(chunkMapper.selectByDocId(docId)).noneMatch(c -> c.getChunkType() == 1 && c.getEmbedding() == null);
            paths.add(documentMapper.selectById(docId).getStoragePath());

            DocumentDtos.UploadView duplicate = documentService.upload(userId, kbId,
                    new MockMultipartFile("file", "it-flow-copy.md", "text/markdown", bytes), false);
            assertThat(duplicate.deduped()).isTrue();
            assertThat(duplicate.action()).isEqualTo("existing_completed");
            assertThat(duplicate.document().id()).isEqualTo(docId);

            RetrievalOutcome outcome = ragService.retrieve(userId, "ERR_IT_FLOW_4021 是什么错误？",
                    List.of(), new Long[]{kbId}, "hybrid");
            assertThat(outcome.isRefused()).as("reason: %s", outcome.getRefusalReason()).isFalse();
            assertThat(outcome.getCitations()).isNotEmpty();
            Citation citation = outcome.getCitations().get(0);
            assertThat(citation.getHeadingPath()).contains("部署排障", "错误码");
            assertThat(citation.getExcerpt()).contains("ERR_IT_FLOW_4021");
            assertThat(outcome.getPassages()).allMatch(p -> p.tokenCount() > 0);

            // Another user must not reach this knowledge base or document.
            final Long kbIdForCheck = kbId;
            final Long docIdForCheck = docId;
            assertThatThrownBy(() -> ownershipService.requireKb(otherUserId, kbIdForCheck)).isInstanceOf(ApiException.class);
            assertThatThrownBy(() -> ownershipService.requireDocument(otherUserId, docIdForCheck)).isInstanceOf(ApiException.class);
            assertThatThrownBy(() -> ragService.retrieve(otherUserId, "端口", List.of(), new Long[]{kbIdForCheck}, "hybrid"))
                    .isInstanceOf(ApiException.class);

            // Store a citation snapshot on an assistant message, then delete the document.
            ChatDtos.SessionView session = chatService.createSession(userId,
                    new ChatDtos.SessionRequest("引用快照测试", List.of(kbId)));
            sessionId = session.id();
            ChatMessage message = new ChatMessage();
            messageId = IdWorker.getId();
            message.setId(messageId);
            message.setSessionId(sessionId);
            message.setUserId(userId);
            message.setRole("assistant");
            message.setContent("答案 [1]");
            message.setStatus("success");
            message.setCitations(objectMapper.valueToTree(List.of(citation)));
            message.setCreatedAt(OffsetDateTime.now());
            message.setUpdatedAt(OffsetDateTime.now());
            messageMapper.insert(message);
            assertThat(chatService.getMessage(userId, messageId).citations().get(0).getSourceDeleted()).isFalse();

            documentService.delete(userId, docId);
            assertThat(documentMapper.selectById(docId)).isNull();
            assertThat(chunkMapper.selectByDocId(docId)).isEmpty();
            ChatDtos.MessageView afterDelete = chatService.getMessage(userId, messageId);
            assertThat(afterDelete.citations()).hasSize(1);
            assertThat(afterDelete.citations().get(0).getSourceDeleted()).isTrue();
            assertThat(afterDelete.citations().get(0).getExcerpt()).contains("ERR_IT_FLOW_4021");
            docIds.clear();
        } finally {
            cleanup(userId, kbId, docIds, paths, sessionId, messageId);
            jdbc.update("DELETE FROM sys_user WHERE id = ?", otherUserId);
        }
    }

    @Test
    void staleParsingTaskIsRecoveredAndManualRetryReprocesses() throws Exception {
        Long userId = register("it_recover");
        Long kbId = null;
        Long docId = null;
        String storagePath = null;
        try {
            KbDtos.KbView kb = kbService.create(userId, new KbDtos.CreateRequest("恢复测试 " + suffix(), null));
            kbId = kb.id();
            byte[] bytes = "# 恢复测试\n\n重启后应自动恢复的文档内容，标记 RECOVER_IT_7788。\n"
                    .getBytes(StandardCharsets.UTF_8);
            String md5 = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("MD5").digest(bytes));
            FileStorageService.TempFile temp = storage.writeTemp(new ByteArrayInputStream(bytes));
            storagePath = storage.persist(temp, kbId, "md");

            OffsetDateTime now = OffsetDateTime.now();
            KbDocument doc = new KbDocument();
            docId = IdWorker.getId();
            doc.setId(docId);
            doc.setKbId(kbId);
            doc.setUserId(userId);
            doc.setFileName("stale.md");
            doc.setFileExt("md");
            doc.setContentType("text/markdown");
            doc.setFileSize((long) bytes.length);
            doc.setFileMd5(md5);
            doc.setStoragePath(storagePath);
            doc.setParseStatus(1);
            doc.setRetryCount(0);
            doc.setChunkCount(0);
            doc.setTaskUpdatedAt(now.minusHours(2));
            doc.setCreatedAt(now);
            doc.setUpdatedAt(now);
            doc.setDeleted(0);
            documentMapper.insert(doc);

            recoveryService.recover(false);
            DocumentDtos.DocumentView recovered = waitForTerminal(userId, kbId, docId);
            assertThat(recovered).isNotNull();
            assertThat(recovered.parseStatus()).as("error: %s", recovered.errorMsg()).isEqualTo(2);
            assertThat(recovered.retryCount()).isEqualTo(1);
            assertThat(recovered.chunkCount()).isGreaterThan(0);

            // Simulate a terminal failure that exhausted retries, then explicitly retry it.
            jdbc.update("UPDATE kb_document SET parse_status = 3, retry_count = 99, error_msg = 'simulated' WHERE id = ?", docId);
            DocumentDtos.UploadView retried = documentService.retry(userId, docId);
            assertThat(retried.action()).isEqualTo("retried");
            DocumentDtos.DocumentView afterRetry = waitForTerminal(userId, kbId, docId);
            assertThat(afterRetry.parseStatus()).as("error: %s", afterRetry.errorMsg()).isEqualTo(2);
            assertThat(afterRetry.retryCount()).isZero();
        } finally {
            cleanup(userId, kbId, docId == null ? List.of() : List.of(docId),
                    storagePath == null ? List.of() : List.of(storagePath), null, null);
        }
    }

    @Test
    void uploadParseAndRetrievePdfAndDocxDocuments() throws Exception {
        Long userId = register("it_richfmt");
        Long kbId = null;
        java.util.ArrayList<Long> docIds = new java.util.ArrayList<>();
        java.util.ArrayList<String> paths = new java.util.ArrayList<>();
        try {
            KbDtos.KbView kb = kbService.create(userId, new KbDtos.CreateRequest("富文档IT " + suffix(), "PDF/DOCX"));
            kbId = kb.id();

            byte[] pdfBytes;
            try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                PDPage page = new PDPage();
                pdf.addPage(page);
                try (PDPageContentStream stream = new PDPageContentStream(pdf, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(50, 700);
                    stream.showText("ERR_PDF_IT_9001 indicates upstream gateway timeout after 30s.");
                    stream.endText();
                }
                pdf.save(out);
                pdfBytes = out.toByteArray();
            }

            byte[] docxBytes;
            try (XWPFDocument docx = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                XWPFParagraph heading = docx.createParagraph();
                heading.setStyle("Heading1");
                heading.createRun().setText("运维手册");
                XWPFParagraph para = docx.createParagraph();
                para.createRun().setText("ERR_DOCX_IT_9002 表示向量索引需要重建并重新解析知识库文档。");
                docx.write(out);
                docxBytes = out.toByteArray();
            }

            DocumentDtos.UploadView pdfUpload = documentService.upload(userId, kbId,
                    new MockMultipartFile("file", "ops.pdf", "application/pdf", pdfBytes), false);
            DocumentDtos.UploadView docxUpload = documentService.upload(userId, kbId,
                    new MockMultipartFile("file", "manual.docx",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docxBytes), false);
            docIds.add(pdfUpload.document().id());
            docIds.add(docxUpload.document().id());

            DocumentDtos.DocumentView pdfDone = waitForTerminal(userId, kbId, pdfUpload.document().id());
            DocumentDtos.DocumentView docxDone = waitForTerminal(userId, kbId, docxUpload.document().id());
            assertThat(pdfDone.parseStatus()).as("pdf error: %s", pdfDone.errorMsg()).isEqualTo(2);
            assertThat(docxDone.parseStatus()).as("docx error: %s", docxDone.errorMsg()).isEqualTo(2);
            paths.add(documentMapper.selectById(pdfDone.id()).getStoragePath());
            paths.add(documentMapper.selectById(docxDone.id()).getStoragePath());

            RetrievalOutcome pdfHit = ragService.retrieve(userId, "ERR_PDF_IT_9001 是什么？",
                    List.of(), new Long[]{kbId}, "hybrid");
            assertThat(pdfHit.isRefused()).isFalse();
            assertThat(pdfHit.getCitations()).anySatisfy(c -> {
                assertThat(c.getDocName()).isEqualTo("ops.pdf");
                assertThat(c.getHeadingPath()).containsExactly("第 1 页");
                assertThat(c.getExcerpt()).contains("ERR_PDF_IT_9001");
            });

            RetrievalOutcome docxHit = ragService.retrieve(userId, "ERR_DOCX_IT_9002 怎么处理？",
                    List.of(), new Long[]{kbId}, "hybrid");
            assertThat(docxHit.isRefused()).isFalse();
            assertThat(docxHit.getCitations()).anySatisfy(c -> {
                assertThat(c.getDocName()).isEqualTo("manual.docx");
                assertThat(c.getHeadingPath()).containsExactly("运维手册");
                assertThat(c.getExcerpt()).contains("ERR_DOCX_IT_9002");
            });
        } finally {
            cleanup(userId, kbId, docIds, paths, null, null);
        }
    }
}
