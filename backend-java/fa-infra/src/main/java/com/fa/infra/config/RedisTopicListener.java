package com.fa.infra.config;

import java.util.function.Consumer;

/**
 * Redis Pub/Sub 频道订阅声明。各业务模块只注册本 record bean，
 * 由 {@link RedisPubSubConfig} 统一挂到单个 {@code RedisMessageListenerContainer}，
 * 避免每个模块各建连接池和监听线程。
 */
public record RedisTopicListener(String topic, Consumer<String> onMessage) {}
