package com.kb.security;

import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.ChatSession;
import com.kb.persistence.entity.KbDocument;
import com.kb.persistence.entity.KbSpace;
import com.kb.persistence.mapper.ChatSessionMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.persistence.mapper.KbSpaceMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Every query that touches user data goes through one of these checks.
 */
@Service
public class OwnershipService {

    private final KbSpaceMapper kbSpaceMapper;
    private final KbDocumentMapper documentMapper;
    private final ChatSessionMapper sessionMapper;
    private final KbProperties props;

    public OwnershipService(KbSpaceMapper kbSpaceMapper, KbDocumentMapper documentMapper,
                            ChatSessionMapper sessionMapper, KbProperties props) {
        this.kbSpaceMapper = kbSpaceMapper;
        this.documentMapper = documentMapper;
        this.sessionMapper = sessionMapper;
        this.props = props;
    }

    public KbSpace requireKb(Long userId, Long kbId) {
        if (kbId == null) {
            throw ApiException.badRequest("kbId 不能为空");
        }
        KbSpace kb = kbSpaceMapper.selectById(kbId);
        if (kb == null || !Objects.equals(kb.getUserId(), userId)) {
            throw ApiException.notFound("知识库不存在");
        }
        return kb;
    }

    public List<KbSpace> requireKbs(Long userId, Collection<Long> kbIds) {
        if (kbIds == null || kbIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<Long> distinct = new LinkedHashSet<>();
        for (Long id : kbIds) {
            if (id != null) {
                distinct.add(id);
            }
        }
        List<KbSpace> result = new ArrayList<>();
        for (Long id : distinct) {
            result.add(requireKb(userId, id));
        }
        return result;
    }

    /**
     * A chat session must not mix knowledge bases from different vector spaces,
     * and the configured embedding model must still match the spaces.
     */
    public List<KbSpace> requireQueryableKbs(Long userId, Collection<Long> kbIds) {
        List<KbSpace> spaces = requireKbs(userId, kbIds);
        if (spaces.isEmpty()) {
            throw ApiException.badRequest("请先为会话选择知识库");
        }
        KbProperties.Ai ai = props.getAi();
        for (KbSpace space : spaces) {
            if (!Objects.equals(space.getEmbeddingModel(), ai.getEmbeddingModel())
                    || !Objects.equals(space.getEmbeddingDim(), ai.getEmbeddingDim())) {
                throw ApiException.badRequest("知识库向量模型与当前配置不一致，请重建该知识库的向量");
            }
            if (!Objects.equals(space.getEmbeddingDim(), spaces.get(0).getEmbeddingDim())
                    || !Objects.equals(space.getEmbeddingModel(), spaces.get(0).getEmbeddingModel())) {
                throw ApiException.badRequest("同一会话不能混用不同向量模型的知识库");
            }
        }
        return spaces;
    }

    public KbDocument requireDocument(Long userId, Long documentId) {
        if (documentId == null) {
            throw ApiException.badRequest("documentId 不能为空");
        }
        KbDocument doc = documentMapper.selectById(documentId);
        if (doc == null || !Objects.equals(doc.getUserId(), userId)) {
            throw ApiException.notFound("文档不存在");
        }
        // If the owning space was deleted, the document is unreachable as well.
        requireKb(userId, doc.getKbId());
        return doc;
    }

    public ChatSession requireSession(Long userId, Long sessionId) {
        if (sessionId == null) {
            throw ApiException.badRequest("sessionId 不能为空");
        }
        ChatSession session = sessionMapper.selectById(sessionId);
        if (session == null || !Objects.equals(session.getUserId(), userId)) {
            throw ApiException.notFound("会话不存在");
        }
        return session;
    }
}
