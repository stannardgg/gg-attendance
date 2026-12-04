package com.fa.checkin.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class LiveBroadcasterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("Redis 可用时经 Pub/Sub 分发；订阅回调能把事件投递到对应会话")
    @SuppressWarnings("unchecked")
    void publishesToRedisAndDeliversLocalBySessionId() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);

        LiveBroadcaster broadcaster = new LiveBroadcaster(mapper, provider);
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.isOpen()).thenReturn(true);
        broadcaster.subscribe(7L, ws);

        broadcaster.broadcast(7L, "EVT_CHECKIN_SUCCESS", Map.of("studentId", 99L));

        ArgumentCaptor<String> jsonCap = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq(LiveBroadcaster.CHANNEL), jsonCap.capture());

        // 模拟另一实例经 Redis 收到同一条消息后本地投递
        broadcaster.deliverLocal(jsonCap.getValue());
        ArgumentCaptor<TextMessage> msgCap = ArgumentCaptor.forClass(TextMessage.class);
        verify(ws).sendMessage(msgCap.capture());
        assertThat(msgCap.getValue().getPayload()).contains("EVT_CHECKIN_SUCCESS");
    }

    @Test
    @DisplayName("Redis 发布失败时自动降级为本机直推")
    @SuppressWarnings("unchecked")
    void fallsBackToLocalWhenRedisFails() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        doThrow(new RuntimeException("redis down"))
                .when(redis).convertAndSend(anyString(), anyString());
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);

        LiveBroadcaster broadcaster = new LiveBroadcaster(mapper, provider);
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.isOpen()).thenReturn(true);
        broadcaster.subscribe(8L, ws);

        broadcaster.broadcast(8L, "EVT_SESSION_CLOSED", Map.of("reason", "manual"));
        verify(ws).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class));
    }
}
