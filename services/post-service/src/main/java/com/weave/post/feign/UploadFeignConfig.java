package com.weave.post.feign;

import com.weave.model.constant.Header;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/**
 * file-service 客户端的专用配置：补上内部调用密钥头。
 * <p>
 * 刻意不加 {@code @Configuration}——按 {@code @FeignClient(configuration = ...)} 使用时，
 * 这样写不会把这个 Bean 扩散到全局 Feign 配置里。
 */
public class UploadFeignConfig {

    @Bean
    public RequestInterceptor internalSecretInterceptor(
            @Value("${weave.internal.secret:}") String internalSecret) {
        return template -> {
            if (internalSecret != null && !internalSecret.isBlank()) {
                template.header(Header.X_INTERNAL_SECRET, internalSecret);
            }
        };
    }
}
