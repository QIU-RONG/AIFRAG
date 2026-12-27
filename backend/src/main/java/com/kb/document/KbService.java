package com.kb.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.KbDocument;
import com.kb.persistence.entity.KbSpace;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.persistence.mapper.KbSpaceMapper;
import com.kb.security.OwnershipService;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;

@Service
public class KbService {

    private final KbSpaceMapper kbSpaceMapper;
    private final KbDocumentMapper documentMapper;
    private final DocumentService documentService;
    private final OwnershipService ownershipService;
    private final KbProperties props;

    public KbService(KbSpaceMapper kbSpaceMapper, KbDocumentMapper documentMapper,
                     DocumentService documentService, OwnershipService ownershipService, KbProperties props) {
        this.kbSpaceMapper = kbSpaceMapper;
        this.documentMapper = documentMapper;
        this.documentService = documentService;
        this.ownershipService = ownershipService;
        this.props = props;
    }

    public List<KbDtos.KbView> list(Long userId) {
        return kbSpaceMapper.selectList(new LambdaQueryWrapper<KbSpace>()
                        .eq(KbSpace::getUserId, userId)
                        .orderByDesc(KbSpace::getCreatedAt))
                .stream().map(this::toView).toList();
    }

    public KbDtos.KbView create(Long userId, KbDtos.CreateRequest request) {
        OffsetDateTime now = OffsetDateTime.now();
        KbSpace kb = new KbSpace();
        kb.setId(IdWorker.getId());
        kb.setUserId(userId);
        kb.setName(request.name().trim());
        kb.setDescription(request.description() == null || request.description().isBlank()
                ? null : request.description().trim());
        kb.setEmbeddingModel(props.getAi().getEmbeddingModel());
        kb.setEmbeddingDim(props.getAi().getEmbeddingDim());
        kb.setCreatedAt(now);
        kb.setUpdatedAt(now);
        kb.setDeleted(0);
        kbSpaceMapper.insert(kb);
        return toView(kb);
    }

    public KbDtos.KbView update(Long userId, Long kbId, KbDtos.UpdateRequest request) {
        KbSpace kb = ownershipService.requireKb(userId, kbId);
        kb.setName(request.name().trim());
        kb.setDescription(request.description() == null || request.description().isBlank()
                ? null : request.description().trim());
        kb.setUpdatedAt(OffsetDateTime.now());
        kbSpaceMapper.updateById(kb);
        return toView(kb);
    }

    public void delete(Long userId, Long kbId) {
        ownershipService.requireKb(userId, kbId);
        List<KbDocument> docs = documentMapper.selectList(new LambdaQueryWrapper<KbDocument>()
                .eq(KbDocument::getKbId, kbId));
        for (KbDocument doc : docs) {
            documentService.delete(userId, doc.getId());
        }
        kbSpaceMapper.deleteById(kbId);
    }

    private KbDtos.KbView toView(KbSpace kb) {
        return new KbDtos.KbView(kb.getId(), kb.getName(), kb.getDescription(), kb.getEmbeddingModel(),
                kb.getEmbeddingDim() == null ? 0 : kb.getEmbeddingDim(), kb.getCreatedAt(), kb.getUpdatedAt());
    }
}
