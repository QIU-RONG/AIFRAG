package com.kb.config;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;

import java.time.Duration;

/**
 * Chat and Embedding providers are configured independently. Both speak the
 * OpenAI-compatible protocol, but they can point to different services.
 * No Spring AI auto-configuration is used, so our RAG pipeline stays the only
 * orchestration entry point.
 */
@Configuration
public class AiConfig {

    private static RetryTemplate noHiddenRetry() {
        // Retries are handled explicitly (and bounded) in EmbeddingService.
        return RetryTemplate.builder().maxAttempts(1).build();
    }

    @Bean
    public ChatModel chatModel(KbProperties props) {
        KbProperties.Ai ai = props.getAi();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(ai.getConnectTimeoutMs());
        factory.setReadTimeout(ai.getChatReadTimeoutMs());
        RestClient.Builder rest = RestClient.builder().requestFactory(factory);

        HttpClient httpClient = HttpClient.create()
                .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS, ai.getConnectTimeoutMs())
                .responseTimeout(Duration.ofMillis(ai.getChatReadTimeoutMs()));
        WebClient.Builder web = WebClient.builder().clientConnector(new ReactorClientHttpConnector(httpClient));

        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(ai.getChatBaseUrl())
                .apiKey(ai.getChatApiKey())
                .restClientBuilder(rest)
                .webClientBuilder(web)
                .build();
        OpenAiChatOptions.Builder optionsBuilder = OpenAiChatOptions.builder()
                .model(ai.getChatModel())
                .temperature(props.getChat().getTemperature())
                .maxTokens(props.getChat().getMaxOutputTokens())
                .streamUsage(true);
        if (ai.getChatReasoningEffort() != null && !ai.getChatReasoningEffort().isBlank()) {
            optionsBuilder.reasoningEffort(ai.getChatReasoningEffort());
        }
        OpenAiChatOptions options = optionsBuilder.build();
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(options)
                .retryTemplate(noHiddenRetry())
                .observationRegistry(ObservationRegistry.NOOP)
                .build();
    }

    @Bean
    public EmbeddingModel embeddingModel(KbProperties props) {
        KbProperties.Ai ai = props.getAi();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(ai.getConnectTimeoutMs());
        factory.setReadTimeout(ai.getEmbeddingReadTimeoutMs());
        RestClient.Builder rest = RestClient.builder().requestFactory(factory);

        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(ai.getEmbeddingBaseUrl())
                .apiKey(ai.getEmbeddingApiKey())
                .restClientBuilder(rest)
                .build();
        OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder()
                .model(ai.getEmbeddingModel())
                .build();
        return new OpenAiEmbeddingModel(api, MetadataMode.EMBED, options, noHiddenRetry(), ObservationRegistry.NOOP);
    }

    @Bean
    public ChatClient chatClient(ChatModel chatModel, KbProperties props) {
        OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder()
                .model(props.getAi().getChatModel())
                .temperature(props.getChat().getTemperature())
                .maxTokens(props.getChat().getMaxOutputTokens())
                .streamUsage(true);
        String effort = props.getAi().getChatReasoningEffort();
        if (effort != null && !effort.isBlank()) {
            builder.reasoningEffort(effort);
        }
        return ChatClient.builder(chatModel).defaultOptions(builder.build()).build();
    }
}
