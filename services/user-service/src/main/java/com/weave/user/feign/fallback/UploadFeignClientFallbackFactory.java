package com.weave.user.feign.fallback;

import com.weave.user.exception.BusinessException;
import com.weave.user.feign.UploadFeignClient;
import com.weave.user.model.eunms.UserApiStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/**
 * file-service 熔断/失败时的兜底：一律抛 503，不能把 tmp/ Key 写入头像。
 */
@Slf4j
@Component
public class UploadFeignClientFallbackFactory implements FallbackFactory<UploadFeignClient> {

    @Override
    public UploadFeignClient create(Throwable cause) {
        return objectNames -> {
            log.error("file-service 头像转正调用失败: keys={}", objectNames, cause);
            throw new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        };
    }
}
