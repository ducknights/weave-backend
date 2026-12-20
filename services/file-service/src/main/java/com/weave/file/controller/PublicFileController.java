package com.weave.file.controller;

import com.weave.file.model.dto.MultipartAbortBody;
import com.weave.file.model.dto.MultipartCompleteBody;
import com.weave.file.model.dto.MultipartInitBody;
import com.weave.file.model.dto.MultipartPartVo;
import com.weave.file.model.dto.MultipartPartsBody;
import com.weave.file.model.dto.PresignItem;
import com.weave.file.model.dto.PresignRequest;
import com.weave.file.model.enums.UploadApiStatus;
import com.weave.file.service.UploadSignService;
import com.weave.model.model.ApiResult;
import com.weave.model.model.dto.file.FilePresignItem;
import com.weave.model.model.dto.file.FilePresignRequest;
import com.weave.model.model.dto.file.MultipartAbortRequest;
import com.weave.model.model.dto.file.MultipartCompleteRequest;
import com.weave.model.model.dto.file.MultipartCompletedPart;
import com.weave.model.model.dto.file.MultipartInitRequest;
import com.weave.model.model.dto.file.MultipartInitResult;
import com.weave.model.model.dto.file.MultipartPartItem;
import com.weave.model.model.dto.file.MultipartPartsRequest;
import com.weave.model.model.dto.file.UploadPurpose;
import com.weave.security.util.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 直传签发接口（前端经网关调用，需登录）。
 * <p>
 * 这是"前端 → file-service 签发 → 业务服务"链路的第一步：签发的对象 Key 一律落在
 * {@code tmp/} 前缀下，前端拿到 URL 后直接 PUT 到对象存储；上传完成后把临时 Key
 * 交给业务服务（保存草稿 / 头像 confirm），由业务服务调用
 * {@code /internal/file/promote} 转正并落库。
 * <p>
 * 与旧实现的区别：以前这一跳在内容服务里（{@code /api/draft/file/**}），由内容服务
 * 代理到 file-service；现在签发直接由 file-service 承担，内容服务不再接触签发逻辑。
 */
@Slf4j
@RestController
@RequestMapping("/api/file")
@RequiredArgsConstructor
public class PublicFileController {

    private final UploadSignService uploadSignService;

    /**
     * 申请单次 PUT 直传 URL（批量）
     */
    @PostMapping("/presign")
    public ResponseEntity<ApiResult<List<PresignItem>>> presign(@RequestBody PresignRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        UploadPurpose purpose = request == null || request.purpose() == null
                ? UploadPurpose.DRAFT : request.purpose();
        List<String> contentTypes = request == null || CollectionUtils.isEmpty(request.files())
                ? List.of()
                : request.files().stream().map(PresignRequest.PresignFile::contentType).toList();

        List<FilePresignItem> items = uploadSignService.presign(
                new FilePresignRequest(userId, contentTypes, purpose));

        List<PresignItem> result = new ArrayList<>(items.size());
        for (FilePresignItem item : items) {
            result.add(new PresignItem(item.objectName(), item.uploadUrl(),
                    "PUT", item.headers(), item.expiresIn()));
        }
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(result));
    }

    /**
     * 初始化分片上传（大文件/视频）
     */
    @PostMapping("/multipart/init")
    public ResponseEntity<ApiResult<MultipartInitResult>> initMultipart(@RequestBody MultipartInitBody body) {
        Long userId = SecurityUtils.getCurrentUserId();
        long size = body == null || body.size() == null ? -1L : body.size();
        MultipartInitResult result = uploadSignService.initMultipart(new MultipartInitRequest(
                userId, body == null ? null : body.contentType(), size, UploadPurpose.DRAFT));
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(result));
    }

    /**
     * 批量申请分片上传 URL
     */
    @PostMapping("/multipart/parts")
    public ResponseEntity<ApiResult<List<MultipartPartVo>>> presignParts(@RequestBody MultipartPartsBody body) {
        Long userId = SecurityUtils.getCurrentUserId();
        List<MultipartPartItem> items = uploadSignService.signParts(new MultipartPartsRequest(
                userId, body.objectName(), body.uploadId(), body.partNumbers()));
        List<MultipartPartVo> result = new ArrayList<>(items.size());
        for (MultipartPartItem item : items) {
            result.add(new MultipartPartVo(item.partNumber(), item.uploadUrl(),
                    "PUT", Map.of(), item.expiresIn()));
        }
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(result));
    }

    /**
     * 提交分片清单，完成分片上传；返回的临时 Key 交给业务服务确认
     */
    @PostMapping("/multipart/complete")
    public ResponseEntity<ApiResult<String>> completeMultipart(@RequestBody MultipartCompleteBody body) {
        Long userId = SecurityUtils.getCurrentUserId();
        List<MultipartCompletedPart> parts = new ArrayList<>();
        if (body != null && body.parts() != null) {
            body.parts().forEach(part -> parts.add(
                    new MultipartCompletedPart(part.partNumber(), part.etag())));
        }
        String objectName = uploadSignService.completeMultipart(new MultipartCompleteRequest(
                userId, body == null ? null : body.objectName(),
                body == null ? null : body.uploadId(), parts));
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(objectName));
    }

    /**
     * 放弃分片上传，释放已上传的分片
     */
    @PostMapping("/multipart/abort")
    public ResponseEntity<ApiResult<Void>> abortMultipart(@RequestBody MultipartAbortBody body) {
        Long userId = SecurityUtils.getCurrentUserId();
        uploadSignService.abortMultipart(new MultipartAbortRequest(
                userId, body == null ? null : body.objectName(),
                body == null ? null : body.uploadId()));
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response());
    }
}
