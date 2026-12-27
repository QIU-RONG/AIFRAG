package com.kb.rag;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.List;

@Component
public class OpenAiLlmGateway implements LlmGateway {

    private final ChatClient chatClient;

    public OpenAiLlmGateway(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    public String complete(String system, String user) {
        String content = chatClient.prompt().system(system).user(user).call().content();
        return content == null ? "" : content;
    }

    @Override
    public Flux<ChatResponse> stream(List<Message> messages) {
        // No advisors here: retrieval, memory and prompt assembly happen exactly once,
        // in our own pipeline.
        return chatClient.prompt(new Prompt(messages)).stream().chatResponse();
    }
}
