package com.kb.config;

import com.kb.chat.ChatCancelBus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

/**
 * Subscribes this instance to the Redis Pub/Sub SSE cancellation channel so
 * cancel requests routed to peer instances immediately stop local streams.
 */
@Configuration
@ConditionalOnBean(RedisConnectionFactory.class)
public class RedisPubSubConfig {

    @Bean
    public RedisMessageListenerContainer chatCancelListenerContainer(RedisConnectionFactory connectionFactory,
                                                                     ChatCancelBus cancelBus) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(
                (message, pattern) -> cancelBus.onCancelMessage(
                        new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic(ChatCancelBus.CHANNEL));
        return container;
    }
}
