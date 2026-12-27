package com.kb.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kb.persistence.entity.ChatMessage;
import org.apache.ibatis.annotations.Param;

import java.time.OffsetDateTime;

public interface ChatMessageMapper extends BaseMapper<ChatMessage> {

    int markGeneratingFailed(@Param("errorMsg") String errorMsg, @Param("now") OffsetDateTime now);
}
