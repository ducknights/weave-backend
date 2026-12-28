package com.weave.model.feign;

import com.weave.model.constant.Header;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

/**
 * 把 gateway 写入的已签名身份请求头透传给下游服务。
 * <p>
 * 只转发白名单内的请求头，不转发 Authorization、Cookie 或内部调用密钥。
 * 没有 HTTP 请求上下文（例如定时任务、异步线程）时不转发，由下游按未登录处理。
 */
public class FeignRequestInterceptor implements RequestInterceptor {

    /**
     * 与 gateway {@code JwtFilter} 写入的五个身份请求头保持一致。
     */
    static final List<String> FORWARDED_HEADERS = List.of(
            Header.X_USER_ID,
            Header.X_USER_ROLES,
            Header.X_USER_AUTHORITIES,
            Header.X_SIGNATURE,
            Header.X_SIGN_TIMESTAMP
    );

    @Override
    public void apply(RequestTemplate template) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servletAttributes)) {
            return;
        }
        HttpServletRequest request = servletAttributes.getRequest();
        for (String name : FORWARDED_HEADERS) {
            String value = request.getHeader(name);
            if (StringUtils.hasText(value)) {
                template.header(name, value);
            }
        }
    }
}
