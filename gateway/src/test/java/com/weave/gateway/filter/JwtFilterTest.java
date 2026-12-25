package com.weave.gateway.filter;

import com.weave.gateway.config.GatewayWhitelistProperties;
import com.weave.gateway.exception.BusinessException;
import com.weave.gateway.model.GatewayStatus;
import com.weave.model.constant.Header;
import com.weave.model.util.JwtUtil;
import com.weave.model.util.SignatureUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtFilterTest {

    private static final long USER_ID = 42L;
    private static final String JWT_SECRET = "WeaveGatewayJwtFilterTestSecretKey20261225";
    private static final String INTERNAL_SECRET = "WeaveGatewayInternalSigningSecret20261225";
    private static final String PROTECTED_PATH = "/api/file/url";
    private static final String WHITELISTED_PATH = "/api/public/posts";

    private JwtUtil jwtUtil;
    private SignatureUtil signatureUtil;
    private RecordingChain chain;
    private JwtFilter filter;

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secretString", JWT_SECRET);
        jwtUtil.init();

        signatureUtil = new SignatureUtil();
        ReflectionTestUtils.setField(signatureUtil, "internalSecret", INTERNAL_SECRET);
        ReflectionTestUtils.setField(signatureUtil, "expires", 60L);

        GatewayWhitelistProperties properties = new GatewayWhitelistProperties();
        properties.setPaths(List.of("GET:/api/public/**", "POST:/api/auth/login"));
        filter = new JwtFilter(properties, jwtUtil, signatureUtil);
        chain = new RecordingChain();
    }

    private String validToken() {
        return jwtUtil.generateJwtToken(USER_ID,
                Map.of("userId", USER_ID,
                        "roles", List.of("USER"),
                        "authorities", List.of("post:read")),
                60_000);
    }

    private MockServerWebExchange exchange(String uri, String authorization) {
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get(uri);
        if (authorization != null) {
            builder.header(Header.AUTHORIZATION, authorization);
        }
        return MockServerWebExchange.from(builder.build());
    }

    @Test
    @DisplayName("受保护路径：没有 Authorization 头时返回 NO_TOKEN，且不调用下游")
    void rejectsMissingAuthorizationOnProtectedPath() {
        MockServerWebExchange exchange = exchange(PROTECTED_PATH, null);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> filter.filter(exchange, chain));

        assertEquals(GatewayStatus.NO_TOKEN, exception.getStatus());
        assertEquals(0, chain.invocations);
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "Basic eA==", "bearer abc", "Bearer", "BearerNoSpace"})
    @DisplayName("受保护路径：任意非 Bearer Authorization 头都返回 TOKEN_INVALID，不能绕过认证")
    void rejectsNonBearerAuthorizationOnProtectedPath(String authorization) {
        MockServerWebExchange exchange = exchange(PROTECTED_PATH, authorization);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> filter.filter(exchange, chain));

        assertEquals(GatewayStatus.TOKEN_INVALID, exception.getStatus());
        assertEquals(0, chain.invocations);
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "Basic eA==", "bearer abc"})
    @DisplayName("白名单路径：非 Bearer Authorization 头同样不会被静默放行")
    void rejectsNonBearerAuthorizationOnWhitelistedPath(String authorization) {
        MockServerWebExchange exchange = exchange(WHITELISTED_PATH, authorization);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> filter.filter(exchange, chain));

        assertEquals(GatewayStatus.TOKEN_INVALID, exception.getStatus());
        assertEquals(0, chain.invocations);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-jwt", "", "   "})
    @DisplayName("受保护路径：Bearer 后没有合法 JWT 时返回 TOKEN_INVALID")
    void rejectsInvalidBearerTokenOnProtectedPath(String token) {
        MockServerWebExchange exchange = exchange(PROTECTED_PATH, Header.BEARER + token);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> filter.filter(exchange, chain));

        assertEquals(GatewayStatus.TOKEN_INVALID, exception.getStatus());
        assertEquals(0, chain.invocations);
    }

    @Test
    @DisplayName("白名单路径：不带凭证时正常匿名放行")
    void allowsAnonymousAccessToWhitelistedPath() {
        MockServerWebExchange exchange = exchange(WHITELISTED_PATH, null);

        filter.filter(exchange, chain).block();

        assertEquals(1, chain.invocations);
        assertSame(exchange, chain.lastExchange);
        assertNull(chain.lastExchange.getRequest().getHeaders().getFirst(Header.X_USER_ID));
    }

    @Test
    @DisplayName("受保护路径：合法 Bearer token 正常解析、签名并转发用户信息")
    void forwardsIdentityForValidBearerToken() {
        MockServerWebExchange exchange = exchange(PROTECTED_PATH, Header.BEARER + validToken());

        filter.filter(exchange, chain).block();

        assertEquals(1, chain.invocations);
        ServerHttpRequest forwarded = chain.lastExchange.getRequest();
        assertEquals(String.valueOf(USER_ID), forwarded.getHeaders().getFirst(Header.X_USER_ID));
        assertEquals("[\"USER\"]", forwarded.getHeaders().getFirst(Header.X_USER_ROLES));
        assertEquals("[\"post:read\"]", forwarded.getHeaders().getFirst(Header.X_USER_AUTHORITIES));
        assertNull(forwarded.getHeaders().getFirst(Header.AUTHORIZATION));

        String signature = forwarded.getHeaders().getFirst(Header.X_SIGNATURE);
        String timestamp = forwarded.getHeaders().getFirst(Header.X_SIGN_TIMESTAMP);
        assertNotNull(signature);
        assertNotNull(timestamp);
        String signedData = forwarded.getHeaders().getFirst(Header.X_USER_ID)
                + forwarded.getHeaders().getFirst(Header.X_USER_ROLES)
                + forwarded.getHeaders().getFirst(Header.X_USER_AUTHORITIES);
        assertTrue(signatureUtil.verifyHmac(signedData, signature, timestamp));
    }

    private static final class RecordingChain implements GatewayFilterChain {

        private int invocations;
        private ServerWebExchange lastExchange;

        @Override
        public Mono<Void> filter(ServerWebExchange exchange) {
            invocations++;
            lastExchange = exchange;
            return Mono.empty();
        }
    }
}
