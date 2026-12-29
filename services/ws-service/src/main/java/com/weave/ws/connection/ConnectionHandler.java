package com.weave.ws.connection;

import com.corundumstudio.socketio.SocketIOClient;
import com.corundumstudio.socketio.annotation.OnConnect;
import com.corundumstudio.socketio.annotation.OnDisconnect;
import com.weave.ws.auth.SocketAuthenticator;
import com.weave.ws.online.OnlineStateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * 长连接生命周期：建连时解析握手 token、登记连接、标记在线；断连时清理并延迟判定真正离线。
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class ConnectionHandler {

    /**
     * 断连后等待多久再删除在线状态，防止"重连瞬间被误判下线"
     */
    private static final long OFFLINE_CHECK_DELAY_SECONDS = 5L;
    /**
     * 用户连接key
     */
    public static final String USER_ID = "userId";

    private final ConnectionRegistry connectionRegistry;
    private final OnlineStateService onlineStateService;
    private final SocketAuthenticator socketAuthenticator;
    private final ThreadPoolTaskScheduler taskScheduler;

    @OnConnect
    public void onConnect(SocketIOClient client) {
        // 握手阶段已经校验过一次，这里再解析一次拿 userId（HMAC 校验开销可忽略）。
        Long userId = socketAuthenticator.authenticate(client.getHandshakeData());
        if (userId == null) {
            log.warn("连接缺少有效身份，主动断开: sessionId={}", client.getSessionId());
            client.disconnect();
            return;
        }
        client.set(USER_ID, userId);
        connectionRegistry.add(userId, client);
        onlineStateService.markOnline(userId);
        log.info("用户上线: userId={}, sessionId={}", userId, client.getSessionId());
    }

    @OnDisconnect
    public void onDisconnect(SocketIOClient client) {
        Long userId = client.get(USER_ID);
        if (userId == null) {
            return;
        }
        connectionRegistry.remove(userId, client);
        // 延迟判定：多端登录时，断开一端不代表用户离线
        taskScheduler.schedule(() -> {
            if (!connectionRegistry.contains(userId)) {
                onlineStateService.markOffline(userId);
                log.info("用户真正下线: userId={}", userId);
            }
        }, Instant.now().plusSeconds(OFFLINE_CHECK_DELAY_SECONDS));
    }
}