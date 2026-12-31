package com.kb.chat;

import com.kb.config.KbProperties;
import com.kb.persistence.entity.ChatMessage;
import com.kb.persistence.entity.ChatSession;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.ChatSessionMapper;
import com.kb.rag.LlmGateway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatSummaryServiceTest {

    private List<ChatMessage> buildMessages(int count) {
        List<ChatMessage> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ChatMessage m = new ChatMessage();
            m.setId((long) (i + 1));
            m.setSessionId(10L);
            m.setRole(i % 2 == 0 ? "user" : "assistant");
            m.setStatus("success");
            m.setContent((i % 2 == 0 ? "问题-" : "回答-") + (i + 1));
            list.add(m);
        }
        return list;
    }

    @Test
    void skipsWhenBelowTriggerThreshold() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        LlmGateway llm = mock(LlmGateway.class);
        KbProperties props = new KbProperties();
        props.getChat().setWindowSize(4);
        props.getChat().setSummaryTriggerMessages(6);

        ChatSession session = new ChatSession();
        session.setId(10L);
        when(sessionMapper.selectById(10L)).thenReturn(session);
        when(messageMapper.selectList(any())).thenReturn(buildMessages(5));

        ChatSummaryService service = new ChatSummaryService(sessionMapper, messageMapper, llm, props);
        assertThat(service.refreshSummarySync(10L)).isFalse();
        verify(llm, never()).complete(anyString(), anyString());
        verify(sessionMapper, never()).updateById(any(ChatSession.class));
    }

    @Test
    void generatesInitialSummaryFromOverflowMessagesAndStripsThinkTags() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        LlmGateway llm = mock(LlmGateway.class);
        KbProperties props = new KbProperties();
        props.getChat().setWindowSize(4);
        props.getChat().setSummaryTriggerMessages(6);
        props.getChat().setSummaryMaxChars(200);

        ChatSession session = new ChatSession();
        session.setId(10L);
        when(sessionMapper.selectById(10L)).thenReturn(session);
        when(messageMapper.selectList(any())).thenReturn(buildMessages(6));
        when(llm.complete(anyString(), anyString()))
                .thenReturn("<think>内部思考</think>\n用户早期询问了配置项 KB_TOMCAT_BASEDIR 并确认默认目录。");

        ChatSummaryService service = new ChatSummaryService(sessionMapper, messageMapper, llm, props);
        assertThat(service.refreshSummarySync(10L)).isTrue();

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(llm).complete(anyString(), promptCaptor.capture());
        assertThat(promptCaptor.getValue()).contains("问题-1", "回答-2");
        assertThat(promptCaptor.getValue()).doesNotContain("问题-3", "回答-6");

        ArgumentCaptor<ChatSession> updateCaptor = ArgumentCaptor.forClass(ChatSession.class);
        verify(sessionMapper).updateById(updateCaptor.capture());
        assertThat(updateCaptor.getValue().getId()).isEqualTo(10L);
        assertThat(updateCaptor.getValue().getSummary())
                .isEqualTo("用户早期询问了配置项 KB_TOMCAT_BASEDIR 并确认默认目录。");
    }

    @Test
    void throttlesIncrementalRefreshAndUsesExistingSummaryOnInterval() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        LlmGateway llm = mock(LlmGateway.class);
        KbProperties props = new KbProperties();
        props.getChat().setWindowSize(4);
        props.getChat().setSummaryTriggerMessages(6);
        props.getChat().setSummaryRefreshInterval(4);

        ChatSession session = new ChatSession();
        session.setId(10L);
        session.setSummary("已有摘要：讨论了 pgvector 索引。");
        when(sessionMapper.selectById(10L)).thenReturn(session);
        // 7 total - 4 window = 3 overflow (not divisible by 4) -> throttled
        when(messageMapper.selectList(any())).thenReturn(buildMessages(7));

        ChatSummaryService service = new ChatSummaryService(sessionMapper, messageMapper, llm, props);
        assertThat(service.refreshSummarySync(10L)).isFalse();
        verify(llm, never()).complete(anyString(), anyString());

        // 8 total - 4 window = 4 overflow (divisible by 4) -> refreshes incrementally
        when(messageMapper.selectList(any())).thenReturn(buildMessages(8));
        when(llm.complete(anyString(), anyString())).thenReturn("更新后摘要：讨论了 pgvector 与限流。");

        assertThat(service.refreshSummarySync(10L)).isTrue();
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(llm).complete(anyString(), promptCaptor.capture());
        assertThat(promptCaptor.getValue()).contains("已有摘要：讨论了 pgvector 索引。");
    }

    @Test
    void swallowsLlmFailureWithoutThrowing() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        LlmGateway llm = mock(LlmGateway.class);
        KbProperties props = new KbProperties();
        props.getChat().setWindowSize(2);
        props.getChat().setSummaryTriggerMessages(4);

        ChatSession session = new ChatSession();
        session.setId(10L);
        when(sessionMapper.selectById(10L)).thenReturn(session);
        when(messageMapper.selectList(any())).thenReturn(buildMessages(4));
        when(llm.complete(anyString(), anyString())).thenThrow(new RuntimeException("llm timeout"));

        ChatSummaryService service = new ChatSummaryService(sessionMapper, messageMapper, llm, props);
        assertThat(service.refreshSummarySync(10L)).isFalse();
        verify(sessionMapper, never()).updateById(any(ChatSession.class));
    }
}
