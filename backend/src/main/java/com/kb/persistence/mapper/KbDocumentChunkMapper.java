package com.kb.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kb.persistence.entity.KbDocumentChunk;
import com.kb.rag.model.ChunkCandidate;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface KbDocumentChunkMapper extends BaseMapper<KbDocumentChunk> {

    int deleteByDocId(@Param("docId") Long docId);

    int insertBatch(@Param("list") List<KbDocumentChunk> list);

    String setConfig(@Param("name") String name, @Param("value") String value);

    String vectorExtensionVersion();

    List<ChunkCandidate> vectorSearch(@Param("queryVector") String queryVector,
                                      @Param("kbIds") Long[] kbIds,
                                      @Param("vecMinScore") double vecMinScore,
                                      @Param("vectorTopK") int vectorTopK,
                                      @Param("fusionTopK") int fusionTopK);

    List<ChunkCandidate> hybridSearch(@Param("queryVector") String queryVector,
                                      @Param("kbIds") Long[] kbIds,
                                      @Param("keywords") List<String> keywords,
                                      @Param("vecMinScore") double vecMinScore,
                                      @Param("vectorTopK") int vectorTopK,
                                      @Param("keywordTopK") int keywordTopK,
                                      @Param("fusionTopK") int fusionTopK);

    List<KbDocumentChunk> selectParentsByIds(@Param("ids") List<Long> ids);

    List<KbDocumentChunk> selectByDocId(@Param("docId") Long docId);

    List<KbDocumentChunk> selectOverviewByDocId(@Param("docId") Long docId);

    KbDocumentChunk selectDetailById(@Param("id") Long id);
}
