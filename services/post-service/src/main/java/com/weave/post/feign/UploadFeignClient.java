package com.weave.post.feign;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.post.feign.fallback.UploadFeignClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/**
 * 调用 file-service 的内部接口：保存/更新草稿时把 {@code tmp/} 对象转正。
 * <p>
 * 身份由公共 {@code FeignRequestInterceptor} 透传 gateway 写入的签名请求头，
 * 不再传 userId 或内部调用密钥；转正仍在数据库事务之外执行。
 */
@FeignClient(name = "file-service", path = "/internal/file", fallbackFactory = UploadFeignClientFallbackFactory.class)
public interface UploadFeignClient {

    /**
     * 批量转正 {@code tmp/} 下的临时对象；逐项返回结果。
     */
    @PostMapping("/promote")
    List<FilePromoteItem> promote(@RequestBody List<String> objectNames);
}
