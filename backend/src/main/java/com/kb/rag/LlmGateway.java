package com.kb.rag;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import reactor.core.publisher.Flux;

import java.util.List;

/**
 * Narrow adapter over Spring AI's ChatClient. Keeps the RAG pipeline independent
 * from the provider SDK and easy to test with a fake gateway.
 */
public interface LlmGateway {

    String complete(String system, String user);

    Flux<ChatResponse> stream(List<Message> messages);
}
