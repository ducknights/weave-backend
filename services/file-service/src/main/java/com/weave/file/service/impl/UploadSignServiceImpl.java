package com.weave.file.service.impl;

import com.weave.file.config.DirectUploadProperties;
import com.weave.file.exception.BusinessException;
import com.weave.file.model.dto.MultipartCompleteBody;
import com.weave.file.model.dto.MultipartInitResult;
import com.weave.file.model.dto.MultipartPartVo;
import com.weave.file.model.dto.PresignItem;
import com.weave.file.model.enums.UploadApiStatus;
import com.weave.file.policy.DraftUploadPolicy;
import com.weave.file.policy.ObjectKeys;
import com.weave.file.policy.UploadPolicy;
import com.weave.file.service.UploadQuota;
import com.weave.file.service.UploadSignService;
import com.weave.minio.util.MinioUtil;
import com.weave.model.constant.Header;
import io.minio.messages.Part;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 上传签发实现。
 * <p>
 * 职责边界（薄服务）：只算 Key、只做签发、只管分片会话，<b>不碰对象内容、不写数据库</b>。
 * <p>
 * 签发一律落在 {@code tmp/} 前缀下：{@code tmp/{userId}/{uuid}.{ext}}。用途不进入 Key，
 * 只决定用哪套策略（允许类型/大小/有效期）。正式 Key 由业务服务确认时转正产生，
 * 未转正的对象交给桶生命周期清理，因此签发阶段不需要任何登记表。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UploadSignServiceImpl implements UploadSignService {

    /**
     * S3/MinIO：除最后一片外每片不得小于 5MB
     */
    private static final long MIN_PART_SIZE = 5L * 1024 * 1024;

    /**
     * S3 硬上限：单次分片上传最多 10000 片
     */
    private static final int HARD_MAX_PARTS = 10_000;

    private static final long MIB = 1024L * 1024L;

    private final MinioUtil minioUtil;
    private final UploadQuota quota;
    private final DirectUploadProperties directUploadProperties;
    private final DraftUploadPolicy draftPolicy;

    @Override
    public List<PresignItem> presign(Long userId, List<String> contentTypes, UploadPolicy policy) {
        requireUser(userId);
        requireEnabled(policy);
        if (CollectionUtils.isEmpty(contentTypes)) {
            throw new BusinessException(UploadApiStatus.INVALID_PARAM);
        }
        if (contentTypes.size() > policy.maxFilesPerBatch()) {
            throw new BusinessException(UploadApiStatus.INVALID_PARAM);
        }

        // 先整体校验再签发，避免部分文件失败时已经消耗了配额/暴露了 URL
        List<String> normalized = new ArrayList<>(contentTypes.size());
        for (String rawContentType : contentTypes) {
            String contentType = policy.normalizeContentType(rawContentType);
            policy.validateType(contentType);
            normalized.add(contentType);
        }
        quota.checkAndIncrease(userId, normalized.size());

        int expiry = policy.presignExpirySeconds();
        List<PresignItem> result = new ArrayList<>(normalized.size());
        for (String contentType : normalized) {
            String objectName = policy.buildTmpObjectName(userId, contentType);
            String uploadUrl = minioUtil.presignPut(objectName, contentType, expiry);
            result.add(new PresignItem(objectName, uploadUrl, "PUT",
                    Map.of(Header.CONTENT_TYPE, contentType), expiry));
            log.info("签发直传 URL: userId={}, objectName={}, contentType={}",
                    userId, objectName, contentType);
        }
        return result;
    }

    @Override
    public MultipartInitResult initMultipart(Long userId, String contentType, long size) {
        requireUser(userId);
        UploadPolicy policy = draftPolicy;
        requireEnabled(policy);
        if (!policy.supportsMultipart()) {
            throw new BusinessException(UploadApiStatus.MULTIPART_UNSUPPORTED);
        }

        String normalized = policy.normalizeContentType(contentType);
        policy.validateTypeAndSize(normalized, size);

        long threshold = directUploadProperties.getMultipartThreshold() == null
                ? 0L : directUploadProperties.getMultipartThreshold().toBytes();
        if (size < threshold) {
            throw new BusinessException(UploadApiStatus.MULTIPART_NOT_REQUIRED);
        }

        int maxParts = resolveMaxParts();
        long partSize = resolvePartSize(size, maxParts);
        long partCount = (size + partSize - 1) / partSize;
        if (partCount < 1 || partCount > HARD_MAX_PARTS) {
            throw new BusinessException(UploadApiStatus.TOO_MANY_PARTS);
        }

        String objectName = policy.buildTmpObjectName(userId, normalized);
        String uploadId = minioUtil.createMultipartUpload(objectName, normalized);
        log.info("初始化分片直传: userId={}, objectName={}, size={}, partSize={}, partCount={}",
                userId, objectName, size, partSize, partCount);

        return new MultipartInitResult(objectName, uploadId, partSize, (int) partCount,
                policy.presignExpirySeconds());
    }

    @Override
    public List<MultipartPartVo> signParts(Long userId, String objectName, String uploadId,
                                           List<Integer> partNumbers) {
        requireUser(userId);
        requireTmpOwnership(objectName, userId);
        if (CollectionUtils.isEmpty(partNumbers)) {
            throw new BusinessException(UploadApiStatus.INVALID_PARAM);
        }
        int batchLimit = Math.max(1, directUploadProperties.getMaxPartsPerBatch());
        if (partNumbers.size() > batchLimit) {
            throw new BusinessException(UploadApiStatus.TOO_MANY_PARTS);
        }

        int expiry = draftPolicy.presignExpirySeconds();
        List<MultipartPartVo> result = new ArrayList<>(partNumbers.size());
        for (Integer partNumber : partNumbers) {
            if (partNumber == null || partNumber < 1 || partNumber > HARD_MAX_PARTS) {
                throw new BusinessException(UploadApiStatus.INVALID_PARAM);
            }
            String uploadUrl = minioUtil.presignUploadPart(objectName, uploadId, partNumber, expiry);
            result.add(new MultipartPartVo(partNumber, uploadUrl, "PUT", Map.of(), expiry));
        }
        return result;
    }

    @Override
    public String completeMultipart(Long userId, String objectName, String uploadId,
                                    List<MultipartCompleteBody.CompletedPart> parts) {
        requireUser(userId);
        requireTmpOwnership(objectName, userId);
        if (CollectionUtils.isEmpty(parts)) {
            throw new BusinessException(UploadApiStatus.INVALID_PARAM);
        }

        List<Part> minioParts = new ArrayList<>(parts.size());
        for (MultipartCompleteBody.CompletedPart part : parts) {
            minioParts.add(new Part(part.partNumber(), normalizeEtag(part.etag())));
        }
        try {
            minioUtil.completeMultipartUpload(objectName, uploadId, minioParts);
        } catch (RuntimeException e) {
            // uploadId 过期 / 不属于该对象 / 分片缺失都会走到这里，统一按会话无效处理
            log.warn("提交分片失败，uploadId 可能已失效: objectName={}", objectName, e);
            throw new BusinessException(UploadApiStatus.MULTIPART_SESSION_INVALID);
        }
        log.info("分片直传完成: objectName={}, parts={}", objectName, minioParts.size());
        return objectName;
    }

    @Override
    public void abortMultipart(Long userId, String objectName, String uploadId) {
        requireUser(userId);
        requireTmpOwnership(objectName, userId);
        try {
            minioUtil.abortMultipartUpload(objectName, uploadId);
        } catch (RuntimeException e) {
            // 会话已过期或已 complete：abort 视为幂等
            log.warn("放弃分片上传失败（可能已失效或已完成）: objectName={}", objectName, e);
        }
    }

    private void requireUser(Long userId) {
        if (userId == null) {
            throw new BusinessException(UploadApiStatus.UNAUTHORIZED);
        }
    }

    private void requireEnabled(UploadPolicy policy) {
        if (!policy.enabled()) {
            throw new BusinessException(UploadApiStatus.UPLOAD_DISABLED);
        }
    }

    /**
     * 分片会话只允许作用在本用户 {@code tmp/} 下的对象
     */
    private void requireTmpOwnership(String objectName, Long userId) {
        if (!StringUtils.hasText(objectName)) {
            throw new BusinessException(UploadApiStatus.INVALID_PARAM);
        }
        if (objectName.contains("..")) {
            throw new BusinessException(UploadApiStatus.FILE_PATH_INVALID);
        }
        if (!ObjectKeys.isTmpOwnedBy(objectName, userId)) {
            throw new BusinessException(UploadApiStatus.FILE_ACCESS_DENIED);
        }
    }

    /**
     * 分片大小：不小于 5MB、不小于配置值，并在分片数超过上限时自动抬大
     */
    private long resolvePartSize(long fileSize, int maxParts) {
        long configured = directUploadProperties.getPartSize() == null
                ? MIN_PART_SIZE : directUploadProperties.getPartSize().toBytes();
        long minimum = Math.max(MIN_PART_SIZE, configured);
        long needed = (fileSize + maxParts - 1) / maxParts;
        long partSize = Math.max(minimum, roundUpToMiB(needed));
        return Math.min(partSize, Integer.MAX_VALUE);
    }

    private int resolveMaxParts() {
        int configured = directUploadProperties.getMaxParts();
        if (configured < 1) {
            return 1;
        }
        return Math.min(configured, HARD_MAX_PARTS);
    }

    private long roundUpToMiB(long bytes) {
        return (bytes + MIB - 1) / MIB * MIB;
    }

    /**
     * 归一化 ETag：去两端引号后重新包上，保证提交给 MinIO 的形式稳定
     */
    private String normalizeEtag(String etag) {
        if (!StringUtils.hasText(etag)) {
            throw new BusinessException(UploadApiStatus.INVALID_PARAM);
        }
        String value = etag.trim();
        if (value.startsWith("\"")) {
            value = value.substring(1);
        }
        if (value.endsWith("\"")) {
            value = value.substring(0, value.length() - 1);
        }
        return "\"" + value + "\"";
    }
}
