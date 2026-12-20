package com.weave.user.feign;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.user.feign.fallback.UploadFeignClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/**
 * 调用 file-service 的内部接口。
 * <p>
 * 头像的签发已经由前端直连 file-service（{@code /api/file/presign}）；
 * 这里只剩确认时的**转正**：{@code tmp/{userId}/**} → {@code {userId}/**}。
 * stat 复核、写 user_info.avatar、删旧头像仍在本服务本地完成。
 */
@FeignClient(name = "file-service",
        path = "/internal/file",
        configuration = UploadFeignConfig.class,
        fallbackFactory = UploadFeignClientFallbackFactory.class)
public interface UploadFeignClient {

    /**
     * 批量转正 {@code tmp/} 下的临时对象；逐项返回结果。
     */
    @PostMapping("/promote")
    List<FilePromoteItem> promote(@RequestBody FilePromoteRequest request);
}
