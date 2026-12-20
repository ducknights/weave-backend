package com.weave.post.service.impl;

import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadErrors;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.mapper.DraftUploadRecordMapper;
import com.weave.post.model.dto.MultipartAbortDto;
import com.weave.post.model.dto.MultipartCompleteDto;
import com.weave.post.model.dto.MultipartInitDto;
import com.weave.post.model.dto.MultipartPartDto;
import com.weave.post.model.dto.MultipartPartsDto;
import com.weave.post.model.entity.DraftUploadRecord;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.MultipartInitVo;
import com.weave.post.model.vo.MultipartPartVo;
import com.weave.post.service.DraftChunkedUploadService;
import com.weave.post.service.DraftUploadPolicy;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.MultipartAbortRequest;
import com.weave.model.model.dto.file.MultipartCompleteRequest;
import com.weave.model.model.dto.file.MultipartCompletedPart;
import com.weave.model.model.dto.file.MultipartInitRequest;
import com.weave.model.model.dto.file.MultipartInitResult;
import com.weave.model.model.dto.file.MultipartPartItem;
import com.weave.model.model.dto.file.MultipartPartsRequest;
import com.weave.model.model.dto.file.UploadPurpose;
import feign.FeignException;
import io.minio.StatObjectResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 草稿资源分片直传服务实现（内容服务侧）。
 * <p>
 * 分片会话（create / parts / complete / abort）由 file-service 负责，那里也是对象 Key 的唯一来源；
 * 本服务保留「init 时登记 PENDING」「complete 后 stat 复核并删除不合规对象」「abort 时清登记」这些**数据面**动作。
 * 两条链路（单次 PUT 与分片）共用同一份登记表，因此清理任务只需要扫一张表。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DraftChunkedUploadServiceImpl implements DraftChunkedUploadService {

    private static final String STATUS_PENDING = "PENDING";

    private final MinioUtil minioUtil;
    private final DraftUploadRecordMapper uploadRecordMapper;
    private final DraftUploadPolicy policy;
    private final UploadFeignClient uploadFeignClient;

    @Override
    public MultipartInitVo init(Long userId, MultipartInitDto dto) {
        requireLogin(userId);

        String contentType = policy.normalizeContentType(dto.getContentType());
        long size = dto.getSize() == null ? -1L : dto.getSize();
        // 本地先做一次类型/大小校验：给出明确错误，也少一次无效的跨服务调用
        policy.validateTypeAndSize(contentType, size);

        MultipartInitResult init;
        try {
            init = uploadFeignClient.initMultipart(new MultipartInitRequest(
                    userId, contentType, size, UploadPurpose.DRAFT));
        } catch (FeignException e) {
            // 类型/大小已在本地校验过，init 的 400 基本只剩「未达分片阈值」
            throw UploadErrors.translate(e, DraftApiStatus.MULTIPART_NOT_REQUIRED);
        }

        uploadRecordMapper.insert(DraftUploadRecord.builder()
                .userId(userId)
                .objectName(init.objectName())
                .fileSize(size)
                .contentType(contentType)
                .status(STATUS_PENDING)
                .createdTime(LocalDateTime.now())
                .updatedTime(LocalDateTime.now())
                .build());

        log.info("初始化分片直传: userId={}, objectName={}, contentType={}, size={}, partSize={}, partCount={}",
                userId, init.objectName(), contentType, size, init.partSize(), init.partCount());

        return MultipartInitVo.builder()
                .objectName(init.objectName())
                .uploadId(init.uploadId())
                .partSize(init.partSize())
                .partCount(init.partCount())
                .expiresIn(init.expiresIn())
                .build();
    }

    @Override
    public List<MultipartPartVo> signParts(Long userId, MultipartPartsDto dto) {
        requireLogin(userId);
        requireOwnership(dto.getObjectName(), userId);

        List<MultipartPartItem> items;
        try {
            items = uploadFeignClient.signParts(new MultipartPartsRequest(
                    userId, dto.getObjectName(), dto.getUploadId(), dto.getPartNumbers()));
        } catch (FeignException e) {
            throw UploadErrors.translate(e, DraftApiStatus.INVALID_PARAM);
        }
        if (items == null) {
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }

        List<MultipartPartVo> result = new ArrayList<>(items.size());
        for (MultipartPartItem item : items) {
            result.add(MultipartPartVo.builder()
                    .partNumber(item.partNumber())
                    .uploadUrl(item.uploadUrl())
                    .method("PUT")
                    .headers(java.util.Map.of())
                    .expiresIn(item.expiresIn())
                    .build());
        }
        return result;
    }

    @Override
    public String complete(Long userId, MultipartCompleteDto dto) {
        requireLogin(userId);
        requireOwnership(dto.getObjectName(), userId);

        List<MultipartCompletedPart> parts = new ArrayList<>(dto.getParts().size());
        for (MultipartPartDto part : dto.getParts()) {
            parts.add(new MultipartCompletedPart(part.getPartNumber(), part.getEtag()));
        }

        String objectName = dto.getObjectName();
        try {
            uploadFeignClient.completeMultipart(new MultipartCompleteRequest(
                    userId, objectName, dto.getUploadId(), parts));
        } catch (FeignException e) {
            throw UploadErrors.translate(e, DraftApiStatus.MULTIPART_SESSION_INVALID);
        }

        // 服务端再校验一次：客户端声明的大小/类型不可信，以对象存储中的实际值为准
        StatObjectResponse stat = minioUtil.statObject(objectName);
        if (stat == null) {
            throw new BusinessException(DraftApiStatus.FILE_NOT_FOUND);
        }
        try {
            policy.validateTypeAndSize(
                    policy.normalizeContentType(stat.contentType()), stat.size());
        } catch (BusinessException e) {
            log.warn("分片上传结果不合规，已删除对象: objectName={}, size={}, contentType={}",
                    objectName, stat.size(), stat.contentType());
            minioUtil.deleteFile(objectName);
            uploadRecordMapper.deleteByObjectName(objectName, userId);
            throw e;
        }

        log.info("分片直传完成: objectName={}, size={}, parts={}",
                objectName, stat.size(), parts.size());
        return objectName;
    }

    @Override
    public void abort(Long userId, MultipartAbortDto dto) {
        requireLogin(userId);
        requireOwnership(dto.getObjectName(), userId);

        try {
            uploadFeignClient.abortMultipart(new MultipartAbortRequest(
                    userId, dto.getObjectName(), dto.getUploadId()));
        } catch (FeignException e) {
            // 会话已失效时 abort 视为幂等：登记记录仍要清掉，交给后续重传覆盖
            log.warn("放弃分片上传失败（可能已失效）: objectName={}", dto.getObjectName(), e);
        }
        // 对象未落盘时删掉登记记录；已 complete 的场景由清理任务按引用状态处理
        uploadRecordMapper.deleteByObjectName(dto.getObjectName(), userId);
        log.info("已放弃分片直传: userId={}, objectName={}", userId, dto.getObjectName());
    }

    private void requireLogin(Long userId) {
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }
    }

    private void requireOwnership(String objectName, Long userId) {
        if (objectName == null || objectName.contains("..")) {
            throw new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
        }
        if (!policy.isOwnedBy(objectName, userId)) {
            throw new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
        }
    }
}
