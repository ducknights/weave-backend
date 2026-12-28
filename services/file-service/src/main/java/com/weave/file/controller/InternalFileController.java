package com.weave.file.controller;

import com.weave.file.policy.AvatarUploadPolicy;
import com.weave.file.policy.DraftUploadPolicy;
import com.weave.file.policy.UploadPolicy;
import com.weave.file.service.FilePromoteService;
import com.weave.model.model.dto.file.FilePromoteItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内部接口：只接受服务间 Feign 调用，不经过网关。
 * <p>
 * 公开的 presign / 分片签名在 {@link PublicFileController}；这里只剩
 * **转正**（业务服务确认时调用）与**策略快照**（排障用）。
 * 身份请求头由 gateway 签名写入、公共 Feign 拦截器原样透传，本服务按签名校验登录态。
 * 返回裸 DTO，不套 {@code ApiResult}，与仓库其它内部 Feign 接口一致。
 */
@Slf4j
@RestController
@RequestMapping("/internal/file")
@RequiredArgsConstructor
public class InternalFileController {

    private final FilePromoteService filePromoteService;
    private final DraftUploadPolicy draftPolicy;
    private final AvatarUploadPolicy avatarPolicy;

    /**
     * 批量转正 {@code tmp/} 下的临时对象；逐项返回结果。
     */
    @PostMapping("/promote")
    @PreAuthorize("isAuthenticated()")
    public List<FilePromoteItem> promote(@RequestBody List<String> objectNames) {
        return filePromoteService.promote(objectNames);
    }

    /**
     * 生效中的策略快照——用于和业务服务的验收配置对比，排查「签发通过但保存被拒」这类问题
     */
    @GetMapping("/policies")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> policies() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", describe(draftPolicy));
        result.put("avatar", describe(avatarPolicy));
        return result;
    }

    private Map<String, Object> describe(UploadPolicy policy) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("enabled", policy.enabled());
        item.put("supportsMultipart", policy.supportsMultipart());
        item.put("presignExpirySeconds", policy.presignExpirySeconds());
        item.put("maxFilesPerBatch", policy.maxFilesPerBatch());
        return item;
    }

    /**
     * 存活探针（Nacos 之外的手工验证用）
     */
    @GetMapping("/health")
    public String health() {
        return "file-service ok";
    }
}
