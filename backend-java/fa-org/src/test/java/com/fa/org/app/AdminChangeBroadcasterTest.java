package com.fa.org.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 广播器行为测试：JSON 事件体形状、空订阅集零开销、坏连接清理不致命。
 *
 * <p>最后一条是语义关键：一个挂掉的连接不能拖垮其余订阅者的推送——
 * 管理页开着不管（电脑休眠/断网）是常态，广播必须对死连接免疫。
 */
class AdminChangeBroadcasterTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AdminChangeBroadcaster broadcaster = new AdminChangeBroadcaster(mapper);

    private WebSocketSession session(boolean open) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.isOpen()).thenReturn(open);
        return s;
    }

    @Test
    @DisplayName("广播 JSON 只含 type / scope / serverTime，不含数据本体")
    void eventBodyCarriesTypeScopeAndServerTimeOnly() throws Exception {
        WebSocketSession s = session(true);
        broadcaster.subscribe(s);

        broadcaster.broadcast(AdminChangeEvent.studentChanged(12));

        ArgumentCaptor<TextMessage> cap = ArgumentCaptor.forClass(TextMessage.class);
        verify(s).sendMessage(cap.capture());
        JsonNode node = mapper.readTree(cap.getValue().getPayload());
        assertThat(node.get("type").asText()).isEqualTo("EVT_STUDENT_CHANGED");
        assertThat(node.get("scope").asText()).isEqualTo("student:12");
        assertThat(node.get("serverTime").asText()).isNotBlank();
    }

    @Test
    @DisplayName("无订阅者时广播是 no-op，不抛异常")
    void broadcastWithNoSubscribersIsNoop() {
        assertThatCode(() -> broadcaster.broadcast(AdminChangeEvent.classChanged(1)))
                .doesNotThrowAnyException();
        assertThat(broadcaster.subscriberCount()).isZero();
    }

    @Test
    @DisplayName("关闭与发信失败的连接被移除，健康连接照常收到推送")
    void brokenSessionsAreDroppedOthersStillReceive() throws Exception {
        WebSocketSession closed = session(false);
        WebSocketSession broken = session(true);
        doThrow(new IOException("boom")).when(broken).sendMessage(any(TextMessage.class));
        WebSocketSession healthy = session(true);
        broadcaster.subscribe(closed);
        broadcaster.subscribe(broken);
        broadcaster.subscribe(healthy);

        broadcaster.broadcast(AdminChangeEvent.faceChanged(7));

        verify(healthy, times(1)).sendMessage(any(TextMessage.class));
        assertThat(broadcaster.subscriberCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("subscribe/unsubscribe 幂等：重复取消不会出错")
    void unsubscribeIsIdempotent() {
        WebSocketSession s = session(true);
        broadcaster.subscribe(s);
        assertThat(broadcaster.subscriberCount()).isEqualTo(1);
        broadcaster.unsubscribe(s);
        broadcaster.unsubscribe(s);
        assertThat(broadcaster.subscriberCount()).isZero();
    }
}
