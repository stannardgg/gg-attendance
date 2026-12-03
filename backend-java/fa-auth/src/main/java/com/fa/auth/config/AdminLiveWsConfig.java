package com.fa.auth.config;

import com.fa.auth.security.TokenBlacklist;
import com.fa.common.security.JwtUtil;
import com.fa.common.security.TokenPayload;
import com.fa.org.app.AdminChangeBroadcaster;
import io.jsonwebtoken.JwtException;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 管理端实时变更通道：`/api/v1/admin/live?token=<JWT>`。
 *
 * <p>为什么放在 fa-auth 而不是 fa-org：握手要校验 JWT + 黑名单，而
 * TokenBlacklist 在 fa-auth；依赖方向是 fa-auth → fa-org，fa-org 拿不到
 * 黑名单。广播器本体（AdminChangeBroadcaster，纯传输组件）仍在 fa-org，
 * 这里只负责端点注册与握手鉴权——和 fa-checkin 的 LiveWsConfig 同一分工。
 *
 * <p>WebSocket 握手带不了 Authorization 头（浏览器限制），JWT 走 query 参数
 * ——与大屏 live 通道同一口径，代价是 token 会进访问日志，所以只用于这个
 * 只读通知通道。事件只含 type/scope（如 EVT_STUDENT_CHANGED + student:12），
 * 不含数据本体，订阅者收到后按当前页面 refetch，数据权限由 GET 接口把关。
 */
@Configuration
@EnableWebSocket
public class AdminLiveWsConfig implements WebSocketConfigurer {

    private static final Logger log = LoggerFactory.getLogger(AdminLiveWsConfig.class);

    /** 契约 java-api.yaml 已登记；SecurityConfig 对 GET 放行，鉴权在本类完成。 */
    static final String PATH = "/api/v1/admin/live";

    private final AdminChangeBroadcaster broadcaster;
    private final JwtUtil jwtUtil;
    private final TokenBlacklist blacklist;

    public AdminLiveWsConfig(AdminChangeBroadcaster broadcaster, JwtUtil jwtUtil,
                             TokenBlacklist blacklist) {
        this.broadcaster = broadcaster;
        this.jwtUtil = jwtUtil;
        this.blacklist = blacklist;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new AdminLiveHandler(), PATH).setAllowedOriginPatterns("*");
    }

    private class AdminLiveHandler extends TextWebSocketHandler {

        /** 验签 + 角色（TEACHER/ADMIN）+ 黑名单，三关全过才允许订阅。 */
        private boolean authorized(WebSocketSession s) {
            URI uri = s.getUri();
            if (uri == null) {
                return false;
            }
            String token = UriComponentsBuilder.fromUri(uri).build()
                    .getQueryParams().getFirst("token");
            if (token == null || token.isBlank()) {
                return false;
            }
            try {
                TokenPayload p = jwtUtil.toPayload(jwtUtil.parse(token));
                if (!"TEACHER".equals(p.role()) && !"ADMIN".equals(p.role())) {
                    return false;
                }
                return !blacklist.isRevoked(p.jti());
            } catch (JwtException | IllegalArgumentException e) {
                return false;
            }
        }

        @Override
        public void afterConnectionEstablished(WebSocketSession s) throws Exception {
            if (!authorized(s)) {
                s.close(CloseStatus.POLICY_VIOLATION.withReason("unauthorized"));
                return;
            }
            broadcaster.subscribe(s);
            s.sendMessage(new TextMessage("{\"type\":\"EVT_CONNECTED\"}"));
            log.info("admin-ws-connected peers={}", broadcaster.subscriberCount());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession s, CloseStatus status) {
            broadcaster.unsubscribe(s);
            log.info("admin-ws-closed peers={}", broadcaster.subscriberCount());
        }

        @Override
        protected void handleTextMessage(WebSocketSession s, TextMessage message) {
            // 只读通知通道：客户端发来的任何内容都忽略
        }
    }
}
