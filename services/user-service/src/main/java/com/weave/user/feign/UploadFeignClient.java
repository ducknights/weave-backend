package com.weave.user.feign;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.user.feign.fallback.UploadFeignClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/**
 * 调用 file-service 的内部接口：头像确认时把 {@code tmp/} 对象转正。
 * <p>
 * 身份由公共 {@code FeignRequestInterceptor} 透传 gateway 写入的签名请求头。
 */
@FeignClient(name = "file-service",
        path = "/internal/file",
        fallbackFactory = UploadFeignClientFallbackFactory.class)
public interface UploadFeignClient {

    /**
     * 批量转正 {@code tmp/} 下的临时对象；逐项返回结果。
     */
    @PostMapping("/promote")
    List<FilePromoteItem> promote(@RequestBody List<String> objectNames);

}
