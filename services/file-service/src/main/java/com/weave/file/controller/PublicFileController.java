package com.weave.file.controller;

import com.weave.file.model.dto.MultipartAbortBody;
import com.weave.file.model.dto.MultipartCompleteBody;
import com.weave.file.model.dto.MultipartInitBody;
import com.weave.file.model.dto.MultipartInitResult;
import com.weave.file.model.dto.MultipartPartVo;
import com.weave.file.model.dto.MultipartPartsBody;
import com.weave.file.model.dto.PresignItem;
import com.weave.file.model.dto.PresignRequest;
import com.weave.file.model.enums.UploadApiStatus;
import com.weave.file.policy.AvatarUploadPolicy;
import com.weave.file.policy.DraftUploadPolicy;
import com.weave.file.service.UploadSignService;
import com.weave.model.model.ApiResult;
import com.weave.security.util.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 直传签发接口（前端经网关调用，需登录）。
 * <p>
 * 签发一律写 {@code tmp/{userId}/{uuid}.{ext}}，前端拿到 URL 后直接 PUT 到对象存储；
 * 上传完成后把临时 Key 交给业务服务（保存草稿 / 头像 confirm），由业务服务调用
 * {@code /internal/file/promote} 转正并落库。
 * <p>
 * 用途通过**入口**区分而不是请求参数：草稿 {@code /presign}、头像 {@code /avatar/presign}，
 * 两者共享同一套 Key 布局，只在校验策略（类型/大小/有效期）上不同。
 */
@Slf4j
@RestController
@RequestMapping("/api/file")
@RequiredArgsConstructor
public class PublicFileController {

    private final UploadSignService uploadSignService;
    private final DraftUploadPolicy draftPolicy;
    private final AvatarUploadPolicy avatarPolicy;

    /**
     * 申请草稿资源的单次 PUT 直传 URL（批量）
     */
    @PostMapping("/presign")
    public ResponseEntity<ApiResult<List<PresignItem>>> presignDraft(@RequestBody PresignRequest request) {
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(
                uploadSignService.presign(SecurityUtils.getCurrentUserId(),
                        contentTypes(request), draftPolicy)));
    }

    /**
     * 申请头像的单次 PUT 直传 URL（一次一个）
     */
    @PostMapping("/avatar/presign")
    public ResponseEntity<ApiResult<List<PresignItem>>> presignAvatar(@RequestBody PresignRequest request) {
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(
                uploadSignService.presign(SecurityUtils.getCurrentUserId(),
                        contentTypes(request), avatarPolicy)));
    }

    /**
     * 初始化分片上传（只有草稿资源支持大文件分片）
     */
    @PostMapping("/multipart/init")
    public ResponseEntity<ApiResult<MultipartInitResult>> initMultipart(@RequestBody MultipartInitBody body) {
        long size = body == null || body.size() == null ? -1L : body.size();
        MultipartInitResult result = uploadSignService.initMultipart(
                SecurityUtils.getCurrentUserId(), body == null ? null : body.contentType(), size);
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(result));
    }

    /**
     * 批量申请分片上传 URL
     */
    @PostMapping("/multipart/parts")
    public ResponseEntity<ApiResult<List<MultipartPartVo>>> presignParts(@RequestBody MultipartPartsBody body) {
        List<MultipartPartVo> result = uploadSignService.signParts(
                SecurityUtils.getCurrentUserId(), body.objectName(), body.uploadId(), body.partNumbers());
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(result));
    }

    /**
     * 提交分片清单，完成分片上传；返回的临时 Key 交给业务服务确认
     */
    @PostMapping("/multipart/complete")
    public ResponseEntity<ApiResult<String>> completeMultipart(@RequestBody MultipartCompleteBody body) {
        String objectName = uploadSignService.completeMultipart(
                SecurityUtils.getCurrentUserId(), body.objectName(), body.uploadId(), body.parts());
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response(objectName));
    }

    /**
     * 放弃分片上传，释放已上传的分片
     */
    @PostMapping("/multipart/abort")
    public ResponseEntity<ApiResult<Void>> abortMultipart(@RequestBody MultipartAbortBody body) {
        uploadSignService.abortMultipart(
                SecurityUtils.getCurrentUserId(), body.objectName(), body.uploadId());
        return ResponseEntity.ok(UploadApiStatus.SUCCESS.response());
    }

    private List<String> contentTypes(PresignRequest request) {
        return request == null || CollectionUtils.isEmpty(request.files())
                ? List.of()
                : request.files().stream().map(PresignRequest.PresignFile::contentType).toList();
    }
}
