package com.fa.org.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 管理端实时变更广播（/api/v1/admin/live）。
 *
 * <p>与 fa-checkin 的 LiveBroadcaster 同一套朴素实现（这里没有 session 维度，
 * 就是全局一个连接集合）：只有一种客户端（管理页）、只有变更通知、没有订阅
 * 语义要协商，不引入 STOMP。
 *
 * <p>广播失败<b>不影响业务</b>：异常吞掉只记日志。数据变更本身已经提交，
 * 推送只是优化——前端掉线时下次 refetch 仍能拿到新数据。
 */
@Component
public class AdminChangeBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(AdminChangeBroadcaster.class);

    private final Set<WebSocketSession> subscribers = ConcurrentHashMap.newKeySet();
    private final ObjectMapper mapper;

    public AdminChangeBroadcaster(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public void subscribe(WebSocketSession session) {
        subscribers.add(session);
    }

    public void unsubscribe(WebSocketSession session) {
        subscribers.remove(session);
    }

    public int subscriberCount() {
        return subscribers.size();
    }

    /** 广播一个变更事件。type 如 EVT_STUDENT_CHANGED，scope 如 student:12。 */
    public void broadcast(AdminChangeEvent event) {
        if (subscribers.isEmpty()) {
            return;
        }
        String text;
        try {
            text = mapper.writeValueAsString(Map.of(
                    "type", event.type(),
                    "scope", event.scope(),
                    "serverTime", OffsetDateTime.now().toString()));
        } catch (Exception e) {
            log.error("admin-ws-serialize-failed type={}", event.type(), e);
            return;
        }
        for (WebSocketSession s : subscribers) {
            if (!s.isOpen()) {
                subscribers.remove(s);
                continue;
            }
            try {
                // 同一 session 的并发发送会抛 IllegalStateException，故加锁
                synchronized (s) {
                    s.sendMessage(new TextMessage(text));
                }
            } catch (IOException | IllegalStateException e) {
                log.warn("admin-ws-send-failed reason={}", e.getMessage());
                subscribers.remove(s);
            }
        }
    }
}
