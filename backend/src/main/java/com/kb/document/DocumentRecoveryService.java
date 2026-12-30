package com.kb.document;

import com.kb.config.KbProperties;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Recovers interrupted work on startup and periodically:
 * stale "parsing" tasks, retryable failures and orphaned pending documents.
 */
@Service
public class DocumentRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(DocumentRecoveryService.class);

    private final KbDocumentMapper documentMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final DocumentTaskDispatcher dispatcher;
    private final KbProperties props;
    private final ReentrantLock recoverLock = new ReentrantLock();

    public DocumentRecoveryService(KbDocumentMapper documentMapper, ChatMessageMapper chatMessageMapper,
                                   DocumentTaskDispatcher dispatcher, KbProperties props) {
        this.documentMapper = documentMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.dispatcher = dispatcher;
        this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        recover(true);
    }

    @Scheduled(fixedDelayString = "${kb.document.retry-scan-interval-ms:15000}")
    public void scheduledRecovery() {
        recover(false);
    }

    public void recover(boolean startup) {
        recoverLock.lock();
        try {
            OffsetDateTime now = OffsetDateTime.now();
            try {
                if (startup) {
                    int interrupted = chatMessageMapper.markGeneratingFailed("服务重启，生成已中断", now);
                    if (interrupted > 0) {
                        log.warn("Marked {} interrupted chat messages as failed on startup", interrupted);
                    }
                }
                KbProperties.Document cfg = props.getDocument();
                List<Long> stale = documentMapper.recoverStaleParsing(cfg.getMaxRetries(),
                        now.minusSeconds(cfg.getStaleTaskTimeoutSeconds()), now, "解析任务超时，已自动恢复");
                List<Long> retryable = documentMapper.requeueRetryableFailures(cfg.getMaxRetries(),
                        now.minusSeconds(cfg.getRetryBackoffSeconds()), now);
                List<Long> pending = documentMapper.listStalePending(
                        now.minusSeconds(cfg.getPendingResubmitDelaySeconds()), 100);
                Set<Long> ids = new LinkedHashSet<>();
                ids.addAll(stale);
                ids.addAll(retryable);
                ids.addAll(pending);
                for (Long id : ids) {
                    dispatcher.submit(id);
                }
                if (!ids.isEmpty()) {
                    log.info("Document recovery resubmitted {} document(s) (stale={}, retryable={}, pending={})",
                            ids.size(), stale.size(), retryable.size(), pending.size());
                }
            } catch (Exception e) {
                log.warn("Document recovery scan failed: {}", e.toString());
            }
        } finally {
            recoverLock.unlock();
        }
    }
}
