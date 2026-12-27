package com.kb.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kb.persistence.entity.KbDocument;
import org.apache.ibatis.annotations.Param;

import java.time.OffsetDateTime;
import java.util.List;

public interface KbDocumentMapper extends BaseMapper<KbDocument> {

    int claimForParse(@Param("id") Long id, @Param("now") OffsetDateTime now);

    int markCompleted(@Param("id") Long id, @Param("chunkCount") int chunkCount, @Param("now") OffsetDateTime now);

    int markFailed(@Param("id") Long id, @Param("errorMsg") String errorMsg, @Param("now") OffsetDateTime now);

    int resetFailedForRetry(@Param("id") Long id, @Param("now") OffsetDateTime now);

    int resetForReparse(@Param("id") Long id, @Param("now") OffsetDateTime now);

    int softDelete(@Param("id") Long id, @Param("now") OffsetDateTime now);

    int touchTask(@Param("id") Long id, @Param("now") OffsetDateTime now);

    List<Long> recoverStaleParsing(@Param("maxRetries") int maxRetries,
                                   @Param("deadline") OffsetDateTime deadline,
                                   @Param("now") OffsetDateTime now,
                                   @Param("errorMsg") String errorMsg);

    List<Long> requeueRetryableFailures(@Param("maxRetries") int maxRetries,
                                        @Param("deadline") OffsetDateTime deadline,
                                        @Param("now") OffsetDateTime now);

    List<Long> listStalePending(@Param("before") OffsetDateTime before, @Param("limit") int limit);

    KbDocument selectByIdForUpdate(@Param("id") Long id);

    KbDocument selectActiveByKbAndMd5(@Param("kbId") Long kbId, @Param("md5") String md5);
}
