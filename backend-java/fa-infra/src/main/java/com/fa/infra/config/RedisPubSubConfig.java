package com.fa.infra.config;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 跨实例广播总线（Redis Pub/Sub）。
 *
 * <p>单容器部署下零副作用；多实例部署时，任意节点提交写操作或推送签到事件，
 * 经 Redis 频道分发到全部在线节点的本地 WebSocket 会话集合与配置缓存。
 */
@Configuration
@ConditionalOnBean(RedisConnectionFactory.class)
public class RedisPubSubConfig {

    private static final Logger log = LoggerFactory.getLogger(RedisPubSubConfig.class);

    @Bean
    public RedisTopicListener sysConfigInvalidateTopicListener(SysConfigReader reader) {
        return new RedisTopicListener(SysConfigReader.INVALIDATE_CHANNEL, msg -> reader.invalidate());
    }

    @Bean
    public RedisMessageListenerContainer faRedisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            List<RedisTopicListener> listeners) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        for (RedisTopicListener l : listeners) {
            MessageListener adapter = (message, pattern) -> {
                try {
                    String body = new String(message.getBody(), StandardCharsets.UTF_8);
                    l.onMessage().accept(body);
                } catch (RuntimeException e) {
                    log.warn("redis-pubsub-dispatch-failed topic={} err={}", l.topic(), e.getMessage());
                }
            };
            container.addMessageListener(adapter, new ChannelTopic(l.topic()));
            log.info("redis-pubsub-subscribed topic={}", l.topic());
        }
        return container;
    }
}
