package com.kb.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.KbDocument;
import com.kb.persistence.entity.KbDocumentChunk;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.security.OwnershipService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DocumentChunkDetailTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void returnsParentChunkDetailWhenOwnedByUser() throws Exception {
        OwnershipService ownership = mock(OwnershipService.class);
        KbDocumentMapper docMapper = mock(KbDocumentMapper.class);
        KbDocumentChunkMapper chunkMapper = mock(KbDocumentChunkMapper.class);

        KbDocumentChunk chunk = new KbDocumentChunk();
        chunk.setId(100L);
        chunk.setKbId(10L);
        chunk.setDocId(20L);
        chunk.setChunkType(0);
        chunk.setTokenCount(312);
        chunk.setContent("完整父切片内容，包含 KB_TOMCAT_BASEDIR 默认值说明。");
        chunk.setMetadata(mapper.readTree("{\"headingPath\":[\"配置项\",\"Tomcat\"]}"));

        KbDocument doc = new KbDocument();
        doc.setId(20L);
        doc.setKbId(10L);
        doc.setUserId(1L);
        doc.setFileName("config.md");

        when(chunkMapper.selectDetailById(100L)).thenReturn(chunk);
        when(ownership.requireDocument(1L, 20L)).thenReturn(doc);

        DocumentService service = new DocumentService(
                ownership, docMapper, chunkMapper,
                mock(FileValidator.class), mock(FileStorageService.class),
                mock(DocumentTaskDispatcher.class), new KbProperties());

        DocumentDtos.ChunkDetailView view = service.getChunkDetail(1L, 100L);

        assertThat(view.id()).isEqualTo(100L);
        assertThat(view.docName()).isEqualTo("config.md");
        assertThat(view.chunkType()).isZero();
        assertThat(view.headingPath()).containsExactly("配置项", "Tomcat");
        assertThat(view.content()).contains("KB_TOMCAT_BASEDIR");
        assertThat(view.tokenCount()).isEqualTo(312);
    }

    @Test
    void rejectsMissingOrCrossTenantChunkWithNotFound() {
        OwnershipService ownership = mock(OwnershipService.class);
        KbDocumentChunkMapper chunkMapper = mock(KbDocumentChunkMapper.class);

        KbDocumentChunk chunk = new KbDocumentChunk();
        chunk.setId(200L);
        chunk.setDocId(99L);
        when(chunkMapper.selectDetailById(200L)).thenReturn(chunk);
        when(ownership.requireDocument(2L, 99L)).thenThrow(ApiException.notFound("文档不存在"));
        when(chunkMapper.selectDetailById(999L)).thenReturn(null);

        DocumentService service = new DocumentService(
                ownership, mock(KbDocumentMapper.class), chunkMapper,
                mock(FileValidator.class), mock(FileStorageService.class),
                mock(DocumentTaskDispatcher.class), new KbProperties());

        assertThatThrownBy(() -> service.getChunkDetail(2L, 200L))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);

        assertThatThrownBy(() -> service.getChunkDetail(2L, 999L))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void listsDocumentChunksWithParentChildStatsAndRejectsCrossTenant() throws Exception {
        OwnershipService ownership = mock(OwnershipService.class);
        KbDocumentChunkMapper chunkMapper = mock(KbDocumentChunkMapper.class);

        KbDocument doc = new KbDocument();
        doc.setId(30L);
        doc.setKbId(10L);
        doc.setUserId(1L);
        doc.setFileName("guide.md");
        doc.setParseStatus(DocumentService.STATUS_COMPLETED);

        KbDocumentChunk parent = new KbDocumentChunk();
        parent.setId(301L);
        parent.setDocId(30L);
        parent.setChunkType(0);
        parent.setChunkIndex(0);
        parent.setTokenCount(420);
        parent.setContent("父切片正文");
        parent.setMetadata(mapper.readTree("{\"headingPath\":[\"简介\"]}"));

        KbDocumentChunk child = new KbDocumentChunk();
        child.setId(302L);
        child.setParentChunkId(301L);
        child.setDocId(30L);
        child.setChunkType(1);
        child.setChunkIndex(1);
        child.setTokenCount(180);
        child.setContent("子切片正文");
        child.setMetadata(mapper.readTree("{\"headingPath\":[\"简介\",\"细节\"]}"));

        when(ownership.requireDocument(1L, 30L)).thenReturn(doc);
        when(ownership.requireDocument(2L, 30L)).thenThrow(ApiException.notFound("文档不存在"));
        when(chunkMapper.selectOverviewByDocId(30L)).thenReturn(List.of(parent, child));

        DocumentService service = new DocumentService(
                ownership, mock(KbDocumentMapper.class), chunkMapper,
                mock(FileValidator.class), mock(FileStorageService.class),
                mock(DocumentTaskDispatcher.class), new KbProperties());

        DocumentDtos.DocumentChunksView view = service.listChunks(1L, 30L);
        assertThat(view.docId()).isEqualTo(30L);
        assertThat(view.fileName()).isEqualTo("guide.md");
        assertThat(view.parentCount()).isEqualTo(1);
        assertThat(view.childCount()).isEqualTo(1);
        assertThat(view.totalTokens()).isEqualTo(420);
        assertThat(view.chunks()).hasSize(2);
        assertThat(view.chunks().get(1).parentChunkId()).isEqualTo(301L);
        assertThat(view.chunks().get(1).headingPath()).containsExactly("简介", "细节");

        assertThatThrownBy(() -> service.listChunks(2L, 30L))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }
}
