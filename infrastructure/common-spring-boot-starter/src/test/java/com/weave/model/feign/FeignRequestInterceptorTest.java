package com.weave.model.feign;

import com.weave.model.constant.Header;
import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Feign 身份请求头透传")
class FeignRequestInterceptorTest {

    private final FeignRequestInterceptor interceptor = new FeignRequestInterceptor();

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("只透传 gateway 写入的五个签名身份请求头")
    void forwardsOnlyGatewayIdentityHeaders() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(Header.X_USER_ID, "1001");
        request.addHeader(Header.X_USER_ROLES, "[\"USER\"]");
        request.addHeader(Header.X_USER_AUTHORITIES, "[\"post:read\"]");
        request.addHeader(Header.X_SIGNATURE, "signed");
        request.addHeader(Header.X_SIGN_TIMESTAMP, "1700000000000");
        request.addHeader(Header.AUTHORIZATION, "Bearer should-not-leave-service");
        request.addHeader("Cookie", "SESSION=should-not-leave-service");
        request.addHeader("X-Internal-Secret", "should-not-leave-service");
        request.addHeader("X-Other", "should-not-leave-service");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        RequestTemplate template = new RequestTemplate();
        interceptor.apply(template);

        assertEquals(List.of("1001"), header(template, Header.X_USER_ID));
        assertEquals(List.of("[\"USER\"]"), header(template, Header.X_USER_ROLES));
        assertEquals(List.of("[\"post:read\"]"), header(template, Header.X_USER_AUTHORITIES));
        assertEquals(List.of("signed"), header(template, Header.X_SIGNATURE));
        assertEquals(List.of("1700000000000"), header(template, Header.X_SIGN_TIMESTAMP));
        assertNull(header(template, Header.AUTHORIZATION));
        assertNull(header(template, "Cookie"));
        assertNull(header(template, "X-Internal-Secret"));
        assertNull(header(template, "X-Other"));
    }

    @Test
    @DisplayName("没有 HTTP 请求上下文时不抛异常，也不带任何头")
    void skipsWhenNoServletRequestContext() {
        RequestTemplate template = new RequestTemplate();

        interceptor.apply(template);

        assertTrue(template.headers().isEmpty());
    }

    @Test
    @DisplayName("只转发存在的头，空值不会写成空请求头")
    void skipsMissingOrBlankHeaders() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(Header.X_USER_ID, "1001");
        request.addHeader(Header.X_SIGNATURE, "   ");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        RequestTemplate template = new RequestTemplate();
        interceptor.apply(template);

        assertEquals(List.of("1001"), header(template, Header.X_USER_ID));
        assertNull(header(template, Header.X_SIGNATURE));
        assertEquals(1, template.headers().size());
    }

    private Collection<String> header(RequestTemplate template, String name) {
        return template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(entry -> entry.getValue())
                .findFirst()
                .orElse(null);
    }
}
