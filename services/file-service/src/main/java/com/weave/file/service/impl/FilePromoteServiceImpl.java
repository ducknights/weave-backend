package com.weave.file.service.impl;

import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;
import com.weave.file.policy.ObjectKeys;
import com.weave.file.service.FilePromoteService;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import io.minio.StatObjectResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 转正实现：{@code tmp/{userId}/{uuid}.{ext}} → {@code {userId}/{uuid}.{ext}}。
 * <p>
 * 关键约定：
 * <ul>
 *   <li><b>映射是确定性的</b>：正式 Key 就是临时 Key 去掉 {@code tmp/}，重复转正得到同一个 Key；</li>
 *   <li><b>幂等</b>：正式对象已存在即视为成功（上次转正成功但响应丢失 / 保存失败后重试）；</li>
 *   <li><b>先 copy 后删</b>：复制成功才删临时对象；删失败不影响正确性，交给桶生命周期兜底；</li>
 *   <li><b>不碰字节</b>：copy 是对象存储的服务端操作，大视频也不占应用内存与带宽。</li>
 * </ul>
 * <p>
 * <b>批内并行</b>：一次保存可能带多张图/多个视频，逐个 copy 会让延迟随文件数线性增长。
 * 因此多对象转正用虚拟线程并发执行（并发度由 {@link #MAX_CONCURRENT_PROMOTES} 限制，
 * 避免一次保存把对象存储打满），返回顺序与请求顺序严格一致，逐项失败语义不变。
 * <p>
 * 孤儿责任分界：转正前停在 {@code tmp/} 的对象由生命周期清理；
 * 转正后的对象由业务服务的引用记录兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FilePromoteServiceImpl implements FilePromoteService {

    /**
     * 单次保存最多同时复制多少个对象。
     * <p>
     * 一批 URL 最多 9 个文件，但一篇草稿可以引用多个批次；这里限制并发是为了
     * 避免"一次保存 30 张图"把对象存储的复制吞吐占满、拖慢其它请求。
     */
    private static final int MAX_CONCURRENT_PROMOTES = 8;

    private final MinioUtil minioUtil;

    /**
     * 并行转正的线程池：固定大小、守护线程。
     * <p>
     * 池大小本身就是并发上限，不需要额外信号量；用固定池而不是"每批建一个池"，
     * 是为了让频繁保存草稿时线程创建开销可忽略（编译目标是 Java 17 的 API，
     * 因此这里不用虚拟线程）。
     */
    private final ExecutorService promoteExecutor = Executors.newFixedThreadPool(
            MAX_CONCURRENT_PROMOTES,
            runnable -> {
                Thread thread = new Thread(runnable, "file-promote");
                thread.setDaemon(true);
                return thread;
            });

    @Override
    public List<FilePromoteItem> promote(FilePromoteRequest request) {
        if (request == null || request.userId() == null) {
            throw new BusinessException(UploadApiStatus.UNAUTHORIZED);
        }
        List<String> keys = request.objectNames();
        if (CollectionUtils.isEmpty(keys)) {
            return List.of();
        }
        // 单对象是常态（头像、只换一张图）：直接做主线程，省掉线程编排
        if (keys.size() == 1) {
            return List.of(promoteOne(request.userId(), keys.get(0)));
        }

        long startedAt = System.nanoTime();
        List<FilePromoteItem> results = promoteInParallel(request.userId(), keys);
        log.info("批量转正完成: count={}, elapsed={}ms", keys.size(), elapsedMillis(startedAt));
        return results;
    }

    /**
     * 并发转正；返回结果与入参顺序一一对应（不是完成顺序）。
     */
    private List<FilePromoteItem> promoteInParallel(Long userId, List<String> keys) {
        List<CompletableFuture<FilePromoteItem>> futures = new ArrayList<>(keys.size());
        for (String tmpObjectName : keys) {
            futures.add(CompletableFuture
                    .supplyAsync(() -> promoteOne(userId, tmpObjectName), promoteExecutor)
                    // promoteOne 已把 RuntimeException 转成失败项；这里兜住 Error 之类，
                    // 保证单个对象的意外不会让整批 join 抛异常
                    .exceptionally(cause -> {
                        log.error("转正任务异常: tmp={}", tmpObjectName, cause);
                        return failure(tmpObjectName, UploadApiStatus.SYSTEM_ERROR);
                    }));
        }
        return futures.stream().map(CompletableFuture::join).toList();
    }

    /**
     * 容器关闭时优雅停掉线程池，避免线程泄漏（守护线程本身也不会阻塞 JVM 退出）。
     */
    @PreDestroy
    void shutdownExecutor() {
        promoteExecutor.shutdown();
        try {
            if (!promoteExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                promoteExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            promoteExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private FilePromoteItem promoteOne(Long userId, String tmpObjectName) {
        if (tmpObjectName == null || tmpObjectName.isBlank() || tmpObjectName.contains("..")) {
            return failure(tmpObjectName, UploadApiStatus.FILE_PATH_INVALID);
        }
        if (!ObjectKeys.isTmp(tmpObjectName)) {
            return failure(tmpObjectName, UploadApiStatus.FILE_PATH_INVALID);
        }
        if (!ObjectKeys.isTmpOwnedBy(tmpObjectName, userId)) {
            return failure(tmpObjectName, UploadApiStatus.FILE_ACCESS_DENIED);
        }
        String finalObjectName = ObjectKeys.toFinal(tmpObjectName);

        try {
            // 1) 已经转正过：直接成功（幂等），顺手清掉可能残留的临时对象
            StatObjectResponse existingFinal = minioUtil.statObject(finalObjectName);
            if (existingFinal != null) {
                deleteTmpQuietly(tmpObjectName);
                log.info("对象已转正，跳过复制: tmp={}, final={}", tmpObjectName, finalObjectName);
                return FilePromoteItem.success(tmpObjectName, finalObjectName);
            }

            // 2) 临时对象必须存在：不存在说明用户没传成功或已被生命周期清理
            StatObjectResponse tmpStat = minioUtil.statObject(tmpObjectName);
            if (tmpStat == null) {
                log.warn("转正失败，临时对象不存在: tmp={}", tmpObjectName);
                return failure(tmpObjectName, UploadApiStatus.FILE_NOT_FOUND);
            }

            // 3) 先 copy 再删源；copy 抛异常时临时对象保持原样，重试仍可成功
            minioUtil.copyObject(tmpObjectName, finalObjectName);
            deleteTmpQuietly(tmpObjectName);
            log.info("对象转正完成: tmp={}, final={}, size={}",
                    tmpObjectName, finalObjectName, tmpStat.size());
            return FilePromoteItem.success(tmpObjectName, finalObjectName);
        } catch (RuntimeException e) {
            log.error("转正异常: tmp={}, final={}", tmpObjectName, finalObjectName, e);
            return failure(tmpObjectName, UploadApiStatus.SYSTEM_ERROR);
        }
    }

    private FilePromoteItem failure(String tmpObjectName, UploadApiStatus status) {
        return FilePromoteItem.failure(tmpObjectName, status.getCode(), status.getMsg());
    }

    /**
     * 删除临时对象是"尽力而为"：删不掉只会多占一份临时存储，桶生命周期会兜底
     */
    private void deleteTmpQuietly(String tmpObjectName) {
        try {
            minioUtil.deleteFile(tmpObjectName);
        } catch (RuntimeException e) {
            log.warn("删除临时对象失败（不影响转正结果）: {}", tmpObjectName, e);
        }
    }

    private long elapsedMillis(long startedAtNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
    }
}
