package com.weave.ws.auth;

import com.corundumstudio.socketio.HandshakeData;
import com.weave.model.constant.Header;
import com.weave.model.model.dto.UserDetailDto;
import com.weave.model.util.JwtUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

/**
 * Socket.IO 握手鉴权。
 * <p>
 * token 支持两种传法，浏览器和原生客户端都能用：
 * <ol>
 *   <li>握手 URL 查询参数：{@code /socket.io/?token=xxx}</li>
 *   <li>请求头：{@code Authorization: Bearer xxx}</li>
 * </ol>
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class SocketAuthenticator {

    private static final String TOKEN_PARAM = "token";

    private final JwtUtil jwtUtil;

    /**
     * 校验握手请求，返回用户ID
     *
     * @return 鉴权失败返回 {@code null}，不要把异常抛给 Netty 的握手线程
     */
    public Long authenticate(HandshakeData data) {
        // 从请求头或查询参数里取 token
        String token = resolveToken(data);
        if (token == null || token.isBlank()) {
            log.debug("Socket 握手缺少 token");
            return null;
        }
        try {
            UserDetailDto user = jwtUtil.getUserDetailFromJWT(token);
            if (user == null || user.getUserId() == null) {
                log.debug("Socket 握手 token 中缺少用户ID");
                return null;
            }
            return user.getUserId();
        } catch (Exception e) {
            // 不记录 token 本身，避免日志泄漏凭证
            log.debug("Socket 握手鉴权失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 取 token：优先查询参数（前端现有方式），其次 Authorization 头
     */
    private String resolveToken(HandshakeData data) {
        String token = data.getSingleUrlParam(TOKEN_PARAM);
        if (token != null && !token.isBlank()) {
            return token;
        }
        String authorization = data.getHttpHeaders().get(Header.AUTHORIZATION);
        if (authorization != null && authorization.startsWith(Header.BEARER)) {
            return authorization.substring(Header.BEARER.length()).trim();
        }
        return null;
    }
}