package com.weave.file.service.impl;

import com.weave.file.config.PromoteExecutorConfig;
import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;
import com.weave.file.policy.ObjectKeys;
import com.weave.file.service.FilePromoteService;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.security.util.SecurityUtils;
import io.minio.StatObjectResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StopWatch;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * 转正实现：把 {@code tmp/} 下的临时对象搬到正式 Key。
 * <p>
 * 契约：
 * <ul>
 *   <li><b>身份来自 gateway 签名的请求头</b>：Feign 调用由公共拦截器透传，file-service 从
 *       {@link SecurityUtils} 取当前用户；不接受客户端直传 userId；</li>
 *   <li><b>幂等</b>：目标正式对象已存在，或请求本身就是自己名下的正式 Key，都直接成功；</li>
 *   <li><b>先 copy 后删</b>：复制成功才删临时对象；删失败不影响正确性，交给桶生命周期兜底；</li>
 *   <li><b>批内并行</b>：执行器由 {@link PromoteExecutorConfig} 提供，返回顺序与请求顺序一致。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FilePromoteServiceImpl implements FilePromoteService {

    private final MinioUtil minioUtil;

    @Qualifier(PromoteExecutorConfig.PROMOTE_EXECUTOR)
    private final Executor promoteExecutor;

    @Override
    public List<FilePromoteItem> promote(List<String> objectNames) {
        Long userId = SecurityUtils.getCurrentUserId();
        if (userId == null) {
            throw new BusinessException(UploadApiStatus.UNAUTHORIZED);
        }
        if (CollectionUtils.isEmpty(objectNames)) {
            return List.of();
        }

        StopWatch watch = new StopWatch("file-promote");
        watch.start();
        try {
            // 单对象是常态（头像、只换一张图）：直接走调用线程，省掉线程编排
            if (objectNames.size() == 1) {
                return List.of(promoteOne(userId, objectNames.get(0)));
            }
            return promoteInParallel(userId, objectNames);
        } finally {
            watch.stop();
            log.info("转正完成: userId={}, count={}, elapsed={}ms",
                    userId, objectNames.size(), watch.getTotalTimeMillis());
        }
    }

    /**
     * 并发转正；返回结果与入参顺序一一对应（不是完成顺序）。
     */
    private List<FilePromoteItem> promoteInParallel(Long userId, List<String> objectNames) {
        List<CompletableFuture<FilePromoteItem>> futures = new ArrayList<>(objectNames.size());
        for (String objectName : objectNames) {
            futures.add(CompletableFuture
                    .supplyAsync(() -> promoteOne(userId, objectName), promoteExecutor)
                    // promoteOne 已把 RuntimeException 转成失败项；这里兜底 Error 等意外
                    .exceptionally(cause -> {
                        log.error("转正任务异常: key={}", objectName, cause);
                        return FilePromoteItem.failure(objectName, UploadApiStatus.SYSTEM_ERROR.getCode());
                    }));
        }
        return futures.stream().map(CompletableFuture::join).toList();
    }

    /**
     * 单个对象转正；非空 {@code tmp/} Key 才需要访问对象存储。
     */
    private FilePromoteItem promoteOne(Long userId, String objectName) {
        if (!StringUtils.hasText(objectName) || objectName.contains("..")) {
            log.warn("转正失败，Key 非法: key={}", objectName);
            return FilePromoteItem.failure(objectName, UploadApiStatus.FILE_PATH_INVALID.getCode());
        }
        // 已转正过（例如编辑草稿时前端回传正式 Key）：幂等成功，不再访问对象存储
        if (ObjectKeys.isOwnedBy(objectName, userId)) {
            return FilePromoteItem.success(objectName, objectName);
        }
        if (!ObjectKeys.isTmpOwnedBy(objectName, userId)) {
            log.warn("转正失败，文件不属于当前用户: userId={}, key={}", userId, objectName);
            return FilePromoteItem.failure(objectName, UploadApiStatus.FILE_ACCESS_DENIED.getCode());
        }

        String finalObjectName = ObjectKeys.toFinal(objectName);
        try {
            // 先看正式对象：上次已复制成功但响应丢失、临时对象又被删掉时，重试仍应成功
            StatObjectResponse existingFinal = minioUtil.statObject(finalObjectName);
            if (existingFinal != null) {
                safeDelete(objectName);
                log.info("对象已转正，跳过复制: userId={}, key={}", userId, objectName);
                return FilePromoteItem.success(objectName, finalObjectName);
            }

            StatObjectResponse tmpStat = minioUtil.statObject(objectName);
            if (tmpStat == null) {
                log.warn("转正失败，临时对象不存在: userId={}, key={}", userId, objectName);
                return FilePromoteItem.failure(objectName, UploadApiStatus.FILE_NOT_FOUND.getCode());
            }

            // 先 copy 再删源；copy 抛异常时临时对象保持原样，重试仍可成功
            minioUtil.copyObject(objectName, finalObjectName);
            safeDelete(objectName);
            log.info("对象转正完成: userId={}, tmp={}, final={}, size={}",
                    userId, objectName, finalObjectName, tmpStat.size());
            return FilePromoteItem.success(objectName, finalObjectName);
        } catch (RuntimeException e) {
            log.error("转正异常: userId={}, tmp={}, final={}", userId, objectName, finalObjectName, e);
            return FilePromoteItem.failure(objectName, UploadApiStatus.SYSTEM_ERROR.getCode());
        }
    }

    /**
     * 删除临时对象是“尽力而为”：删不掉只会多占一份临时存储，桶生命周期会兜底。
     */
    private void safeDelete(String key) {
        try {
            minioUtil.deleteFile(key);
        } catch (RuntimeException e) {
            log.warn("删除临时对象失败（不影响转正结果）: key={}", key, e);
        }
    }
}
