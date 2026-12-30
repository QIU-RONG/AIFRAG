package com.kb.it;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.ChatSession;
import com.kb.persistence.entity.KbDocumentChunk;
import com.kb.persistence.mapper.ChatSessionMapper;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.rag.EmbeddingService;
import com.kb.rag.HybridRetriever;
import com.kb.rag.model.ChunkCandidate;
import com.kb.security.RateLimitService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Requires real PostgreSQL (pgvector 0.8+ and pg_trgm), Redis and an
 * OpenAI-compatible embedding endpoint. Run with: mvn verify
 */
@SpringBootTest
class InfrastructureIT {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    KbDocumentChunkMapper chunkMapper;
    @Autowired
    ChatSessionMapper sessionMapper;
    @Autowired
    HybridRetriever hybridRetriever;
    @Autowired
    StringRedisTemplate redisTemplate;
    @Autowired
    RateLimitService rateLimitService;
    @Autowired
    EmbeddingService embeddingService;
    @Autowired
    KbProperties props;
    @Autowired
    ObjectMapper objectMapper;

    @Test
    void extensionVersionsAndSettingsArePresent() {
        String vectorVersion = jdbc.queryForObject(
                "SELECT extversion FROM pg_extension WHERE extname = 'vector'", String.class);
        String trgmVersion = jdbc.queryForObject(
                "SELECT extversion FROM pg_extension WHERE extname = 'pg_trgm'", String.class);
        assertThat(vectorVersion).isNotNull();
        assertThat(HybridRetriever.versionAtLeast(vectorVersion, 0, 8, 0))
                .as("pgvector >= 0.8.0 is required for hnsw.iterative_scan, got %s", vectorVersion).isTrue();
        assertThat(trgmVersion).isNotBlank();

        redisTemplate.opsForValue().set("it:ping:" + UUID.randomUUID(), "pong", Duration.ofSeconds(10));
        String key = "it:ping:" + UUID.randomUUID();
        redisTemplate.opsForValue().set(key, "pong", Duration.ofSeconds(10));
        assertThat(redisTemplate.opsForValue().get(key)).isEqualTo("pong");
        redisTemplate.delete(key);

        String rlSubject = "it:" + UUID.randomUUID();
        try {
            RateLimitService.Decision d1 = rateLimitService.check("it", rlSubject, 2, 30);
            RateLimitService.Decision d2 = rateLimitService.check("it", rlSubject, 2, 30);
            RateLimitService.Decision d3 = rateLimitService.check("it", rlSubject, 2, 30);
            assertThat(d1.allowed()).isTrue();
            assertThat(d1.remaining()).isEqualTo(1);
            assertThat(d2.allowed()).isTrue();
            assertThat(d2.remaining()).isZero();
            assertThat(d3.allowed()).isFalse();
            assertThat(d3.retryAfterSeconds()).isBetween(1L, 30L);
        } finally {
            redisTemplate.delete("kb:ratelimit:it:" + rlSubject);
        }

        float[] vector = embeddingService.embedQuery("向量维度连通性验证");
        assertThat(vector).hasSize(props.getAi().getEmbeddingDim());
    }

    @Test
    void vectorKeywordArrayAndJsonbMappingsWorkOnRealDatabase() {
        long userId = IdWorker.getId();
        long kbId = IdWorker.getId();
        long docId = IdWorker.getId();
        long parentId = IdWorker.getId();
        long childId = IdWorker.getId();
        long secondChildId = IdWorker.getId();
        long sessionId = IdWorker.getId();
        String md5 = UUID.randomUUID().toString().replace("-", "");
        float[] embedding = new float[1024];
        Arrays.fill(embedding, 0, 8, 0.125f);
        float[] queryVector = new float[1024];
        Arrays.fill(queryVector, 0, 8, -0.125f);
        try {
            jdbc.update("INSERT INTO sys_user (id, username, password_hash) VALUES (?, ?, ?)",
                    userId, "it_" + md5.substring(0, 12), "x");
            jdbc.update("INSERT INTO kb_space (id, user_id, name, embedding_model, embedding_dim) VALUES (?, ?, ?, ?, ?)",
                    kbId, userId, "it-kb", props.getAi().getEmbeddingModel(), props.getAi().getEmbeddingDim());
            jdbc.update("""
                            INSERT INTO kb_document
                                (id, kb_id, user_id, file_name, file_ext, file_size, file_md5, storage_path,
                                 parse_status, chunk_count)
                            VALUES (?, ?, ?, 'it.md', 'md', 10, ?, 'it/test.md', 2, 3)
                            """, docId, kbId, userId, md5);

            ObjectNode metadata = objectMapper.createObjectNode();
            metadata.putArray("headingPath").add("故障排查");
            metadata.put("chunkType", "child");

            KbDocumentChunk parent = new KbDocumentChunk();
            parent.setId(parentId);
            parent.setKbId(kbId);
            parent.setDocId(docId);
            parent.setChunkType(0);
            parent.setChunkIndex(0);
            parent.setTokenCount(3);
            parent.setContent("故障排查");
            parent.setMetadata(metadata.deepCopy());
            parent.setCreatedAt(OffsetDateTime.now());

            KbDocumentChunk child = new KbDocumentChunk();
            child.setId(childId);
            child.setKbId(kbId);
            child.setDocId(docId);
            child.setParentChunkId(parentId);
            child.setChunkType(1);
            child.setChunkIndex(1);
            child.setTokenCount(20);
            child.setContent("错误码 ERR_IT_4021 表示 Embedding 服务返回 429，需要退避重试。");
            child.setMetadata(metadata);
            child.setEmbedding(embedding);
            child.setCreatedAt(OffsetDateTime.now());

            KbDocumentChunk secondChild = new KbDocumentChunk();
            secondChild.setId(secondChildId);
            secondChild.setKbId(kbId);
            secondChild.setDocId(docId);
            secondChild.setParentChunkId(parentId);
            secondChild.setChunkType(1);
            secondChild.setChunkIndex(2);
            secondChild.setTokenCount(24);
            secondChild.setContent("在 EmbeddingService 中触发 ERR_IT_4021 时，会按指数退避策略重试最多 4 次。");
            secondChild.setMetadata(metadata.deepCopy());
            secondChild.setEmbedding(embedding);
            secondChild.setCreatedAt(OffsetDateTime.now());
            chunkMapper.insertBatch(List.of(parent, child, secondChild));

            List<ChunkCandidate> vectorHits = hybridRetriever.retrieve("vector", embedding, (List<String>) null, new Long[]{kbId});
            assertThat(vectorHits).isNotEmpty();
            assertThat(vectorHits.stream().map(ChunkCandidate::getChunkId)).contains(childId, secondChildId);
            assertThat(vectorHits.get(0).getVecScore()).isCloseTo(1.0, within(1e-4));
            assertThat(vectorHits.get(0).getMetadata().path("headingPath").get(0).asText()).isEqualTo("故障排查");

            // Opposite query vector: vector branch is filtered out, multi-keyword word_similarity
            // branch must find both chunks and rank the chunk matching both keywords first.
            List<ChunkCandidate> keywordHits = hybridRetriever.retrieve(
                    "hybrid", queryVector, List.of("ERR_IT_4021", "EmbeddingService"), new Long[]{kbId});
            assertThat(keywordHits).hasSizeGreaterThanOrEqualTo(2);
            assertThat(keywordHits.get(0).getChunkId()).isEqualTo(secondChildId);
            assertThat(keywordHits.get(0).getKwRank()).isEqualTo(1);
            assertThat(keywordHits.get(0).getKwScore()).isGreaterThanOrEqualTo(0.8);
            assertThat(keywordHits.get(0).getVecScore()).isEqualTo(0.0);
            assertThat(keywordHits.get(0).getRrfScore()).isGreaterThan(0.0);
            ChunkCandidate singleKwHit = keywordHits.stream()
                    .filter(c -> c.getChunkId().equals(childId)).findFirst().orElseThrow();
            assertThat(singleKwHit.getKwRank()).isEqualTo(2);
            assertThat(singleKwHit.getKwScore()).isGreaterThanOrEqualTo(0.8);

            ChatSession session = new ChatSession();
            session.setId(sessionId);
            session.setUserId(userId);
            session.setTitle("数组映射验证");
            session.setKbIds(new Long[]{kbId, kbId + 1});
            session.setCreatedAt(OffsetDateTime.now());
            session.setUpdatedAt(OffsetDateTime.now());
            session.setDeleted(0);
            sessionMapper.insert(session);
            ChatSession loaded = sessionMapper.selectById(sessionId);
            assertThat(loaded.getKbIds()).containsExactly(kbId, kbId + 1);
        } finally {
            jdbc.update("DELETE FROM chat_session WHERE id = ?", sessionId);
            jdbc.update("DELETE FROM kb_document_chunk WHERE doc_id = ?", docId);
            jdbc.update("DELETE FROM kb_document WHERE id = ?", docId);
            jdbc.update("DELETE FROM kb_space WHERE id = ?", kbId);
            jdbc.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }
}
