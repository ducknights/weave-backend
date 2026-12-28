package com.weave.post.feign.fallback;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.model.enums.DraftApiStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/**
 * file-service 熔断/失败时的兜底：一律抛 503。
 * 转正失败就没有正式 Key，不能降级为放行 tmp/ Key。
 */
@Slf4j
@Component
public class UploadFeignClientFallbackFactory implements FallbackFactory<UploadFeignClient> {

    @Override
    public UploadFeignClient create(Throwable cause) {
        return objectNames -> {
            log.error("file-service 转正调用失败: keys={}", objectNames, cause);
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        };
    }
}
