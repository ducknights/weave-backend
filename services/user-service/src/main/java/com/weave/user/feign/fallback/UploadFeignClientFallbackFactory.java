package com.weave.user.feign.fallback;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.UploadFeignClient;
import com.weave.user.model.eunms.UserApiStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * file-service 熔断/失败时的兜底：一律抛 503。
 * <p>
 * 不能降级为"直接放行 tmp/ Key"：一旦把临时 Key 写进 {@code user_info.avatar}，
 * 桶生命周期清理后头像就会集体 404。
 */
@Slf4j
@Component
public class UploadFeignClientFallbackFactory implements FallbackFactory<UploadFeignClient> {

    @Override
    public UploadFeignClient create(Throwable cause) {
        return new UploadFeignClient() {
            @Override
            public List<FilePromoteItem> promote(FilePromoteRequest request) {
                log.error("file-service 头像转正调用失败: keys={}",
                        request == null ? null : request.objectNames(), cause);
                throw new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
            }
        };
    }
}
