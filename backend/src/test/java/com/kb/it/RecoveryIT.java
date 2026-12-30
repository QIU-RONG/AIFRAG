package com.kb.it;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kb.chat.ChatDtos;
import com.kb.chat.ChatService;
import com.kb.document.DocumentDtos;
import com.kb.document.DocumentRecoveryService;
import com.kb.document.DocumentService;
import com.kb.document.FileStorageService;
import com.kb.document.KbDtos;
import com.kb.document.KbService;
import com.kb.security.AuthDtos;
import com.kb.security.AuthService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Crash/restart recovery paths that the normal upload/chat flows cannot trigger
 * on demand: interrupted "generating" chat messages, orphaned pending documents
 * and retryable failures older than the backoff window.
 */
@SpringBootTest
class RecoveryIT {

    @Autowired
    AuthService authService;
    @Autowired
    KbService kbService;
    @Autowired
    DocumentService documentService;
    @Autowired
    DocumentRecoveryService recoveryService;
    @Autowired
    FileStorageService storage;
    @Autowired
    ChatService chatService;
    @Autowired
    JdbcTemplate jdbc;

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private Long register(String prefix) {
        var view = authService.register(new AuthDtos.RegisterRequest(prefix + "_" + suffix(), "testpass123", "IT"));
        return view.user().id();
    }

    private DocumentDtos.DocumentView waitForTerminal(Long userId, Long kbId, Long docId) throws InterruptedException {
        for (int i = 0; i < 120; i++) {
            DocumentDtos.DocumentView doc = documentService.list(userId, kbId).stream()
                    .filter(d -> d.id().equals(docId)).findFirst().orElse(null);
            if (doc != null && (doc.parseStatus() == 2 || doc.parseStatus() == 3)) {
                return doc;
            }
            Thread.sleep(500);
        }
        return null;
    }

    private void insertMessage(Long id, Long sessionId, Long userId, String content, String status,
                               String errorMsg, OffsetDateTime at) {
        jdbc.update("""
                        INSERT INTO chat_message
                            (id, session_id, user_id, role, content, status, error_msg, created_at, updated_at)
                        VALUES (?, ?, ?, 'assistant', ?, ?, ?, ?, ?)
                        """,
                id, sessionId, userId, content, status, errorMsg, at, at);
    }

    private void insertDocument(Long id, Long kbId, Long userId, String fileName, byte[] bytes,
                                String storagePath, String md5, int parseStatus, int retryCount,
                                String errorMsg, OffsetDateTime taskUpdatedAt) {
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.update("""
                        INSERT INTO kb_document
                            (id, kb_id, user_id, file_name, file_ext, content_type, file_size, file_md5,
                             storage_path, parse_status, retry_count, error_msg, chunk_count,
                             task_updated_at, created_at, updated_at)
                        VALUES (?, ?, ?, ?, 'md', 'text/markdown', ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)
                        """,
                id, kbId, userId, fileName, (long) bytes.length, md5, storagePath,
                parseStatus, retryCount, errorMsg, taskUpdatedAt, now, now);
    }

    private void cleanupChat(Long userId, Long sessionId, List<Long> messageIds) {
        for (Long messageId : messageIds) {
            jdbc.update("DELETE FROM chat_message WHERE id = ?", messageId);
        }
        if (sessionId != null) {
            jdbc.update("DELETE FROM chat_session WHERE id = ?", sessionId);
        }
        if (userId != null) {
            jdbc.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }

    private void cleanupDocs(Long userId, Long kbId, List<Long> docIds, List<String> storagePaths) {
        for (Long docId : docIds) {
            jdbc.update("DELETE FROM kb_document_chunk WHERE doc_id = ?", docId);
            jdbc.update("DELETE FROM kb_document WHERE id = ?", docId);
        }
        if (kbId != null) {
            jdbc.update("DELETE FROM kb_document_chunk WHERE doc_id IN (SELECT id FROM kb_document WHERE kb_id = ?)", kbId);
            jdbc.update("DELETE FROM kb_document WHERE kb_id = ?", kbId);
        }
        for (String path : storagePaths) {
            storage.deleteQuietly(path);
        }
        if (kbId != null) {
            jdbc.update("DELETE FROM kb_space WHERE id = ?", kbId);
        }
        if (userId != null) {
            jdbc.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }

    @Test
    void startupMarksInterruptedGeneratingMessagesAsFailedButKeepsContent() {
        Long userId = register("it_chat_recover");
        Long sessionId = null;
        List<Long> messageIds = new ArrayList<>();
        try {
            sessionId = chatService.createSession(userId,
                    new ChatDtos.SessionRequest("重启恢复测试", List.of())).id();
            OffsetDateTime old = OffsetDateTime.now().minusMinutes(5);
            long generatingId = IdWorker.getId();
            long cancelledId = IdWorker.getId();
            long failedId = IdWorker.getId();
            insertMessage(generatingId, sessionId, userId, "半截回答内容", "generating", null, old);
            insertMessage(cancelledId, sessionId, userId, "已取消内容", "cancelled", "用户取消生成", old);
            insertMessage(failedId, sessionId, userId, "", "failed", "模型生成失败", old);
            messageIds.addAll(List.of(generatingId, cancelledId, failedId));

            recoveryService.recover(true);

            Map<String, Object> interrupted = jdbc.queryForMap(
                    "SELECT status, content, error_msg FROM chat_message WHERE id = ?", generatingId);
            assertThat(interrupted.get("status")).isEqualTo("failed");
            assertThat(interrupted.get("content")).isEqualTo("半截回答内容");
            assertThat((String) interrupted.get("error_msg")).contains("服务重启");

            // Terminal rows are not rewritten by startup recovery.
            Map<String, Object> cancelled = jdbc.queryForMap(
                    "SELECT status, error_msg FROM chat_message WHERE id = ?", cancelledId);
            assertThat(cancelled.get("status")).isEqualTo("cancelled");
            assertThat(cancelled.get("error_msg")).isEqualTo("用户取消生成");
        } finally {
            cleanupChat(userId, sessionId, messageIds);
        }
    }

    @Test
    void pendingAndRetryableDocumentsAreRecoveredByPeriodicScan() throws Exception {
        Long userId = register("it_doc_recover");
        Long kbId = null;
        List<Long> docIds = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        try {
            kbId = kbService.create(userId, new KbDtos.CreateRequest("恢复测试 " + suffix(), null)).id();
            OffsetDateTime old = OffsetDateTime.now().minusMinutes(10);

            byte[] pendingBytes = "# 待处理恢复\n\n重启后自动恢复：PENDING_RECOVER_7788 应由扫描重新入队。\n"
                    .getBytes(StandardCharsets.UTF_8);
            byte[] retryBytes = "# 失败重试恢复\n\n自动重试恢复：RETRY_RECOVER_8899 应从失败状态重新入队。\n"
                    .getBytes(StandardCharsets.UTF_8);
            String pendingPath = persist(kbId, pendingBytes);
            paths.add(pendingPath);
            String retryPath = persist(kbId, retryBytes);
            paths.add(retryPath);

            long pendingId = IdWorker.getId();
            long retryId = IdWorker.getId();
            insertDocument(pendingId, kbId, userId, "pending.md", pendingBytes, pendingPath,
                    md5(pendingBytes), 0, 0, null, old);
            insertDocument(retryId, kbId, userId, "retry.md", retryBytes, retryPath,
                    md5(retryBytes), 3, 1, "simulated failure", old);
            docIds.addAll(List.of(pendingId, retryId));

            recoveryService.recover(false);
            recoveryService.recover(false); // concurrent scans must stay idempotent

            DocumentDtos.DocumentView pending = waitForTerminal(userId, kbId, pendingId);
            DocumentDtos.DocumentView retry = waitForTerminal(userId, kbId, retryId);
            assertThat(pending).isNotNull();
            assertThat(pending.parseStatus()).as("error: %s", pending.errorMsg()).isEqualTo(2);
            assertThat(pending.chunkCount()).isGreaterThan(0);
            assertThat(pending.retryCount()).isZero();
            assertThat(retry).isNotNull();
            assertThat(retry.parseStatus()).as("error: %s", retry.errorMsg()).isEqualTo(2);
            assertThat(retry.chunkCount()).isGreaterThan(0);
            assertThat(retry.retryCount()).isEqualTo(1);
        } finally {
            cleanupDocs(userId, kbId, docIds, paths);
        }
    }

    private String persist(Long kbId, byte[] bytes) {
        FileStorageService.TempFile temp = storage.writeTemp(new ByteArrayInputStream(bytes));
        return storage.persist(temp, kbId, "md");
    }

    private static String md5(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    }
}
