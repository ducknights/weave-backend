package com.weave.post.service.impl;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.model.model.dto.file.UploadPurpose;
import com.weave.minio.util.MinioUtil;
import com.weave.post.config.DirectUploadProperties;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.mapper.FileObjectRecordMapper;
import com.weave.post.model.entity.FileObjectRecord;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.FileObjectInfo;
import com.weave.post.service.DraftResourceService;
import com.weave.post.service.DraftUploadPolicy;
import io.minio.StatObjectResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 草稿资源确认实现。
 * <p>
 * 链路：前端 → file-service 签发 {@code tmp/} URL → 直传对象存储 →
 * 保存/更新草稿时调用本服务：转正（file-service copy）→ 校验 → 本地事务写 post_resource。
 * <p>
 * 孤儿责任划分：
 * <ul>
 *   <li>没走到这里（用户上传后放弃）→ 对象停在 {@code tmp/}，桶生命周期兜底；</li>
 *   <li>转正成功但后续落库失败 → 正式前缀留下 PENDING 记录，清理任务在保留期后删除；</li>
 *   <li>已引用对象被移除（改稿/删草稿）→ 退回 PENDING，同样由清理任务删除。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DraftResourceServiceImpl implements DraftResourceService {

    private static final int CLEANUP_BATCH_SIZE = 200;

    private static final String PURPOSE_DRAFT = "DRAFT";

    private static final String STATUS_PENDING = "PENDING";

    private final MinioUtil minioUtil;
    private final DirectUploadProperties properties;
    private final FileObjectRecordMapper objectRecordMapper;
    private final DraftUploadPolicy policy;
    private final UploadFeignClient uploadFeignClient;

    @Override
    public ResolvedResources resolve(Long userId, List<String> objectNames) {
        List<String> keys = normalize(objectNames);
        if (keys.isEmpty()) {
            return ResolvedResources.empty();
        }
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }

        // 1) 先分类：tmp/ Key 需要转正，正式 Key 直接沿用
        Map<String, String> tmpToFinal = new LinkedHashMap<>();
        Set<String> promotedFinals = new LinkedHashSet<>();
        for (String key : keys) {
            if (policy.isTmpKey(key)) {
                if (!policy.isTmpOwnedBy(key, userId)) {
                    throw new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
                }
                tmpToFinal.put(key, policy.toFinalObjectName(key));
            } else if (!policy.isManagedKey(key) || !policy.isOwnedBy(key, userId)) {
                // 既不是本用户的 tmp/ Key，也不是本用户的正式 Key：拒绝
                throw new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
            }
        }

        // 2) 批量转正（幂等：已转正的 Key 直接返回同一正式 Key）
        if (!tmpToFinal.isEmpty()) {
            promote(userId, new ArrayList<>(tmpToFinal.keySet()), promotedFinals);
        }

        // 3) 逐个校验并收集元信息（正式 Key 才落库）
        List<String> finalKeys = new ArrayList<>(keys.size());
        Map<String, FileObjectInfo> infos = new HashMap<>();
        for (String key : keys) {
            String finalKey = tmpToFinal.getOrDefault(key, key);
            FileObjectInfo info = validateFinalObject(userId, finalKey);
            finalKeys.add(finalKey);
            infos.put(finalKey, info);
        }

        // 4) 只为本次新转正的对象登记 PENDING；沿用旧 Key 的不动（它们可能已经是 REFERENCED）
        for (String finalKey : promotedFinals) {
            FileObjectInfo info = infos.get(finalKey);
            objectRecordMapper.insertPendingIfAbsent(userId, PURPOSE_DRAFT, finalKey,
                    info == null ? null : info.size(),
                    info == null ? null : info.contentType());
        }
        return new ResolvedResources(finalKeys, infos);
    }

    /**
     * 调 file-service 转正；任何一项失败都让本次保存失败（宁可让用户重传，也不写半个引用）。
     */
    private void promote(Long userId, List<String> tmpKeys, Set<String> promotedFinals) {
        List<FilePromoteItem> items;
        try {
            items = uploadFeignClient.promote(
                    new FilePromoteRequest(userId, UploadPurpose.DRAFT, tmpKeys));
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("调用 file-service 转正失败: userId={}, keys={}", userId, tmpKeys, e);
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }
        if (items == null || items.size() != tmpKeys.size()) {
            log.error("file-service 转正返回数量不匹配: 期望={}, 实际={}",
                    tmpKeys.size(), items == null ? 0 : items.size());
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }
        for (FilePromoteItem item : items) {
            if (!item.succeeded()) {
                log.warn("转正失败: tmp={}, code={}, error={}",
                        item.tmpObjectName(), item.code(), item.error());
                throw mapPromoteFailure(item);
            }
            promotedFinals.add(item.objectName());
        }
    }

    /**
     * 把 file-service 的失败码映射成内容服务的错误码（对前端语义保持一致）
     */
    private BusinessException mapPromoteFailure(FilePromoteItem item) {
        return switch (item.code()) {
            case 404 -> new BusinessException(DraftApiStatus.FILE_NOT_FOUND);
            case 403 -> new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
            case 400 -> new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
            default -> new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        };
    }

    /**
     * 校验正式对象：存在性、归属、类型与大小；不合规的对象直接删除，避免占用存储。
     */
    private FileObjectInfo validateFinalObject(Long userId, String finalKey) {
        if (finalKey.contains("..")) {
            throw new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
        }
        if (!policy.isOwnedBy(finalKey, userId)) {
            throw new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
        }
        StatObjectResponse stat = minioUtil.statObject(finalKey);
        if (stat == null) {
            throw new BusinessException(DraftApiStatus.FILE_NOT_FOUND);
        }
        String contentType = policy.normalizeContentType(stat.contentType());
        try {
            policy.validateTypeAndSize(contentType, stat.size());
        } catch (BusinessException e) {
            // 类型/大小不合规：删除对象与登记，避免占用存储
            minioUtil.deleteFile(finalKey);
            objectRecordMapper.deleteByObjectKey(finalKey, userId);
            throw e;
        }
        return new FileObjectInfo(finalKey, stat.size(), contentType);
    }

    @Override
    public void markReferenced(Long userId, List<String> finalObjectNames, Map<String, FileObjectInfo> infos) {
        if (userId == null || CollectionUtils.isEmpty(finalObjectNames) || CollectionUtils.isEmpty(infos)) {
            return;
        }
        for (String objectName : finalObjectNames) {
            if (infos.get(objectName) == null) {
                continue;
            }
            objectRecordMapper.markReferenced(objectName, userId);
        }
    }

    @Override
    public void markUnreferenced(Long userId, List<String> finalObjectNames) {
        if (userId == null || CollectionUtils.isEmpty(finalObjectNames)) {
            return;
        }
        for (String objectName : finalObjectNames) {
            if (!StringUtils.hasText(objectName)
                    || !policy.isManagedKey(objectName)
                    || !policy.isOwnedBy(objectName, userId)) {
                continue;
            }
            objectRecordMapper.markUnreferenced(objectName, userId);
        }
    }

    @Override
    public int cleanupExpired() {
        LocalDateTime deadline = LocalDateTime.now().minus(properties.getRetention());
        int total = 0;
        while (true) {
            List<FileObjectRecord> rows = objectRecordMapper.selectExpiredPending(deadline, CLEANUP_BATCH_SIZE);
            if (CollectionUtils.isEmpty(rows)) {
                break;
            }
            for (FileObjectRecord row : rows) {
                boolean deleted = minioUtil.deleteFile(row.getObjectKey());
                if (!deleted) {
                    log.warn("清理已转正对象失败或文件已不存在: {}", row.getObjectKey());
                }
                objectRecordMapper.deleteById(row.getId());
                total++;
            }
            if (rows.size() < CLEANUP_BATCH_SIZE) {
                break;
            }
        }
        if (total > 0) {
            log.info("清理未被引用的已转正对象完成，共 {} 个", total);
        }
        return total;
    }

    /**
     * 过滤空路径
     */
    private List<String> normalize(List<String> objectNames) {
        if (CollectionUtils.isEmpty(objectNames)) {
            return List.of();
        }
        return objectNames.stream()
                .filter(StringUtils::hasText)
                .toList();
    }
}
