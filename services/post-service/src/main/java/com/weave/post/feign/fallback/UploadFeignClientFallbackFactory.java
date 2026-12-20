package com.weave.post.feign.fallback;

import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.model.model.dto.file.FilePresignItem;
import com.weave.model.model.dto.file.FilePresignRequest;
import com.weave.model.model.dto.file.MultipartAbortRequest;
import com.weave.model.model.dto.file.MultipartCompleteRequest;
import com.weave.model.model.dto.file.MultipartInitRequest;
import com.weave.model.model.dto.file.MultipartInitResult;
import com.weave.model.model.dto.file.MultipartPartItem;
import com.weave.model.model.dto.file.MultipartPartsRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * file-service 熔断/失败时的兜底：一律抛 503。
 * <p>
 * 这里不能"降级为放行"——签发不了 URL 就没有可用的上传通道，
 * 悄悄返回空结果只会让前端拿到空 URL 更难排查。
 */
@Slf4j
@Component
public class UploadFeignClientFallbackFactory implements FallbackFactory<UploadFeignClient> {

    @Override
    public UploadFeignClient create(Throwable cause) {
        return new UploadFeignClient() {

            @Override
            public List<FilePresignItem> presign(FilePresignRequest request) {
                throw unavailable("presign", cause);
            }

            @Override
            public MultipartInitResult initMultipart(MultipartInitRequest request) {
                throw unavailable("multipart/init", cause);
            }

            @Override
            public List<MultipartPartItem> signParts(MultipartPartsRequest request) {
                throw unavailable("multipart/parts", cause);
            }

            @Override
            public String completeMultipart(MultipartCompleteRequest request) {
                throw unavailable("multipart/complete", cause);
            }

            @Override
            public void abortMultipart(MultipartAbortRequest request) {
                throw unavailable("multipart/abort", cause);
            }

            private BusinessException unavailable(String action, Throwable cause) {
                log.error("file-service 调用失败: action={}", action, cause);
                return new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
            }
        };
    }
}
