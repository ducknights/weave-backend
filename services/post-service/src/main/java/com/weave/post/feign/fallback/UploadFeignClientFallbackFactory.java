package com.weave.post.feign.fallback;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.model.enums.DraftApiStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * file-service 熔断/失败时的兜底：一律抛 503。
 * <p>
 * 这里不能"降级为放行"——转正失败就没有正式 Key，悄悄放过只会把 tmp/ Key 写进库、
 * 让内容在生命周期清理后集体失效。
 */
@Slf4j
@Component
public class UploadFeignClientFallbackFactory implements FallbackFactory<UploadFeignClient> {

    @Override
    public UploadFeignClient create(Throwable cause) {
        return new UploadFeignClient() {
            @Override
            public List<FilePromoteItem> promote(FilePromoteRequest request) {
                log.error("file-service 转正调用失败: keys={}",
                        request == null ? null : request.objectNames(), cause);
                throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
            }
        };
    }
}
