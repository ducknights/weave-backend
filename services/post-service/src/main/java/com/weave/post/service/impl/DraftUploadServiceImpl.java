package com.weave.post.service.impl;

import com.weave.post.config.DirectUploadProperties;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadErrors;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.mapper.DraftUploadRecordMapper;
import com.weave.post.model.entity.DraftUploadRecord;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.FileObjectInfo;
import com.weave.post.model.vo.PresignFileVo;
import com.weave.post.service.DraftUploadPolicy;
import com.weave.post.service.DraftUploadService;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.FilePresignItem;
import com.weave.model.model.dto.file.FilePresignRequest;
import com.weave.model.model.dto.file.UploadPurpose;
import feign.FeignException;
import io.minio.StatObjectResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 草稿资源直传服务实现（内容服务侧）。
 * <p>
 * 分工：
 * <ul>
 *   <li>**签发**（对象 Key + 预签名 URL）委托给 file-service——同一套 Key 规则只存在于那里；</li>
 *   <li>**登记**（{@code draft_upload_record}）、**验收**（stat + 归属/类型/大小）、**清理**留在本地。
 *       这样保存草稿的事务里没有跨服务调用，登记状态与草稿落库仍是同一次本地事务。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DraftUploadServiceImpl implements DraftUploadService {

    // 批量清理数量
    private static final int CLEANUP_BATCH_SIZE = 200;

    private static final String STATUS_PENDING = "PENDING";

    private final MinioUtil minioUtil;
    private final DirectUploadProperties properties;
    private final DraftUploadRecordMapper uploadRecordMapper;
    private final DraftUploadPolicy policy;
    private final UploadFeignClient uploadFeignClient;

    /**
     * 申请直传 URL 并登记上传任务。
     */
    @Override
    public List<PresignFileVo> presign(Long userId, List<String> contentTypes) {
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }
        if (CollectionUtils.isEmpty(contentTypes)) {
            throw new BusinessException(DraftApiStatus.INVALID_PARAM);
        }

        List<String> normalizedTypes = new ArrayList<>(contentTypes.size());
        for (String rawContentType : contentTypes) {
            // 先按验收白名单过一遍：明显不合法的类型不必占用一次跨服务调用
            String contentType = policy.normalizeContentType(rawContentType);
            policy.validateType(contentType);
            normalizedTypes.add(contentType);
        }

        List<FilePresignItem> items;
        try {
            items = uploadFeignClient.presign(
                    new FilePresignRequest(userId, normalizedTypes, UploadPurpose.DRAFT));
        } catch (FeignException e) {
            throw UploadErrors.translate(e, DraftApiStatus.INVALID_FILE_TYPE);
        }
        if (items == null || items.size() != normalizedTypes.size()) {
            log.error("file-service 返回数量不匹配: 期望={}, 实际={}",
                    normalizedTypes.size(), items == null ? 0 : items.size());
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }

        List<PresignFileVo> result = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            FilePresignItem item = items.get(i);
            String contentType = normalizedTypes.get(i);
            // 登记上传任务，保存草稿时按 objectName 标记 REFERENCED
            uploadRecordMapper.insert(DraftUploadRecord.builder()
                    .userId(userId)
                    .objectName(item.objectName())
                    .contentType(contentType)
                    .status(STATUS_PENDING)
                    .createdTime(LocalDateTime.now())
                    .updatedTime(LocalDateTime.now())
                    .build());
            result.add(PresignFileVo.builder()
                    .objectName(item.objectName())
                    .uploadUrl(item.uploadUrl())
                    .headers(item.headers())
                    .expiresIn(item.expiresIn())
                    .build());
            log.info("生成直传 URL: userId={}, objectName={}, contentType={}",
                    userId, item.objectName(), contentType);
        }
        return result;
    }

    /**
     * 校验直传资源并标记已引用。
     */
    @Override
    public Map<String, FileObjectInfo> validateResources(Long userId, List<String> objectNames) {
        if (CollectionUtils.isEmpty(objectNames)) {
            return Map.of();
        }
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }

        Map<String, FileObjectInfo> result = new HashMap<>();
        for (String objectName : objectNames) {
            if (!StringUtils.hasText(objectName)) {
                continue;
            }
            if (objectName.contains("..")) {
                throw new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
            }
            if (!policy.isOwnedBy(objectName, userId)) {
                throw new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
            }
            // 获取文件元信息
            StatObjectResponse stat = minioUtil.statObject(objectName);
            if (stat == null) {
                throw new BusinessException(DraftApiStatus.FILE_NOT_FOUND);
            }
            // 归一化内容类型
            String contentType = policy.normalizeContentType(stat.contentType());
            try {
                policy.validateTypeAndSize(contentType, stat.size());
            } catch (BusinessException e) {
                // 类型/大小不合规，直接删除，避免占用存储
                minioUtil.deleteFile(objectName);
                throw e;
            }
            result.put(objectName, new FileObjectInfo(objectName, stat.size(), contentType));
        }
        return result;
    }

    /**
     * 标记直传资源为已引用。
     */
    @Override
    public void markReferenced(Long userId, List<String> objectNames, Map<String, FileObjectInfo> infos) {
        if (userId == null || CollectionUtils.isEmpty(objectNames) || CollectionUtils.isEmpty(infos)) {
            return;
        }
        for (String objectName : objectNames) {
            if (infos.get(objectName) == null) {
                continue;
            }
            uploadRecordMapper.markReferenced(objectName, userId);
        }
    }

    /**
     * 标记直传资源为未引用。
     */
    @Override
    public void markUnreferenced(Long userId, List<String> objectNames) {
        if (userId == null || CollectionUtils.isEmpty(objectNames)) {
            return;
        }
        for (String objectName : objectNames) {
            if (!StringUtils.hasText(objectName)
                    || !policy.isManagedKey(objectName)
                    || !policy.isOwnedBy(objectName, userId)) {
                continue;
            }
            uploadRecordMapper.markUnreferenced(objectName, userId);
        }
    }

    /**
     * 清理未被引用的直传文件。
     */
    @Override
    public int cleanupExpired() {
        // 计算截止时间(当前时间减去保留期限)
        LocalDateTime deadline = LocalDateTime.now().minus(properties.getRetention());
        int total = 0;
        while (true) {
            List<DraftUploadRecord> rows = uploadRecordMapper.selectExpiredPending(deadline, CLEANUP_BATCH_SIZE);
            if (CollectionUtils.isEmpty(rows)) {
                break;
            }
            for (DraftUploadRecord row : rows) {
                boolean deleted = minioUtil.deleteFile(row.getObjectName());
                if (!deleted) {
                    log.warn("清理直传文件失败或文件已不存在: {}", row.getObjectName());
                }
                uploadRecordMapper.deleteById(row.getId());
                total++;
            }
            if (rows.size() < CLEANUP_BATCH_SIZE) {
                break;
            }
        }
        if (total > 0) {
            log.info("清理未被引用的直传文件完成，共 {} 个", total);
        }
        return total;
    }
}
