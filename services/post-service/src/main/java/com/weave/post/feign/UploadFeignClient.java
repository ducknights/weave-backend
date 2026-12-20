package com.weave.post.feign;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.post.feign.fallback.UploadFeignClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/**
 * 调用 file-service 的内部接口。
 * <p>
 * 签发（presign / 分片签名）已经下放到 file-service 的公开接口，前端直连；
 * 内容服务只剩一件事：保存/更新草稿时把 {@code tmp/} 对象**转正**。
 * 归属校验、stat 复核、引用记录与孤儿清理仍在本服务本地完成，
 * 因此落库事务里没有跨服务调用（转正在事务外完成）。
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
