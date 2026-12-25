package com.weave.gateway.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weave.gateway.config.GatewayWhitelistProperties;
import com.weave.gateway.model.GatewayStatus;
import com.weave.model.model.dto.UserDetailDto;
import com.weave.model.util.SignatureUtil;
import lombok.extern.slf4j.Slf4j;
import com.weave.model.util.JwtUtil;
import com.weave.model.constant.Header;
import com.weave.gateway.exception.BusinessException;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

@Slf4j
@Component
public class JwtFilter implements GlobalFilter {

    private final GatewayWhitelistProperties whitelistProperties;
    private final JwtUtil jwtUtil;
    private final SignatureUtil signatureUtil;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private List<GatewayWhitelistProperties.WhitelistEntry> whitelistEntries;

    public JwtFilter(GatewayWhitelistProperties whitelistProperties, JwtUtil jwtUtil, SignatureUtil signatureUtil) {
        this.whitelistProperties = whitelistProperties;
        this.jwtUtil = jwtUtil;
        this.signatureUtil = signatureUtil;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {

        ServerHttpRequest request = exchange.getRequest();
        String path = request.getPath().value();
        HttpMethod httpMethod = request.getMethod();
        String jwt = request.getHeaders().getFirst(Header.AUTHORIZATION);
        boolean whitelisted = isWhitelist(path, httpMethod);

        // 1：没有凭证时只放行白名单，其余请求一律要求登录
        if (jwt == null) {
            if (!whitelisted) {
                throw new BusinessException(GatewayStatus.NO_TOKEN);
            }
            return chain.filter(exchange);
        }

        // 2：只要携带了凭证，就必须是 Bearer 格式；不能静默跳过解析
        if (!jwt.startsWith(Header.BEARER)) {
            throw new BusinessException(GatewayStatus.TOKEN_INVALID);
        }

        // 3：去掉 Bearer 前缀并解析 JWT
        String token = jwt.substring(Header.BEARER.length());
        try {
            // 从 JWT 解析出用户详情对象，按字段拆成多个内部 header
            UserDetailDto userDetails = jwtUtil.getUserDetailFromJWT(token);
            String userId = String.valueOf(userDetails.getUserId());
            String rolesJson = toJson(userDetails.getRoles());
            String authoritiesJson = toJson(userDetails.getAuthorities());

            // 获取当前时间戳，参与签名
            long timestamp = System.currentTimeMillis();
            String signature = signatureUtil.calculateHmac(userId + rolesJson + authoritiesJson, timestamp);
            ServerHttpRequest mutatedRequest = request.mutate()
                    .headers(headers -> {
                        headers.remove(Header.AUTHORIZATION);
                        headers.set(Header.X_USER_ID, userId);
                        headers.set(Header.X_USER_ROLES, rolesJson);
                        headers.set(Header.X_USER_AUTHORITIES, authoritiesJson);
                        headers.set(Header.X_SIGNATURE, signature);
                        headers.set(Header.X_SIGN_TIMESTAMP, String.valueOf(timestamp));
                    })
                    .build();
            exchange = exchange.mutate().request(mutatedRequest).build();
        } catch (Exception e) {
            throw new BusinessException(GatewayStatus.TOKEN_INVALID);
        }

        // 4：把请求向下传递
        return chain.filter(exchange);
    }

    private boolean isWhitelist(String path, HttpMethod httpMethod) {
        if (whitelistEntries == null) {
            whitelistEntries = whitelistProperties.parseEntries();
        }
        return whitelistEntries.stream()
                .anyMatch(entry -> {
                    boolean methodMatch = entry.method() == null || entry.method() == httpMethod;
                    boolean pathMatch = pathMatcher.match(entry.pathPattern(), path);
                    return methodMatch && pathMatch;
                });
    }

    private String toJson(Object obj) throws JsonProcessingException {
        return objectMapper.writeValueAsString(obj);
    }
}
