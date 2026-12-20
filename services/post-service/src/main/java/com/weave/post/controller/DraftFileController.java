package com.weave.post.controller;

import com.weave.post.model.dto.MultipartAbortDto;
import com.weave.post.model.dto.MultipartCompleteDto;
import com.weave.post.model.dto.MultipartInitDto;
import com.weave.post.model.dto.MultipartPartsDto;
import com.weave.post.model.dto.PresignUploadDto;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.MultipartInitVo;
import com.weave.post.model.vo.MultipartPartVo;
import com.weave.post.model.vo.PresignFileVo;
import com.weave.post.service.DraftChunkedUploadService;
import com.weave.post.service.DraftUploadService;
import com.weave.model.model.ApiResult;
import com.weave.security.util.SecurityUtils;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 草稿文件控制器
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/draft/file")
public class DraftFileController {

    private final DraftUploadService draftUploadService;
    private final DraftChunkedUploadService chunkedUploadService;

    /**
     * 申请直传 URL（推荐）
     * <p>
     * 前端拿到 URL 后直接 PUT 到 MinIO，字节不经过网关和本服务。
     *
     * @param dto 文件描述列表（文件名、MIME 类型、大小）
     * @return 每个文件的对象 Key、上传 URL 及必须携带的请求头
     */
    @PostMapping("/presign")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<List<PresignFileVo>>> presign(@Valid @RequestBody PresignUploadDto dto) {
        Long userId = SecurityUtils.getCurrentUserId();
        List<PresignFileVo> result = draftUploadService.presign(userId, dto.getContentTypes());
        return ResponseEntity.ok(DraftApiStatus.SUCCESS.response(result));
    }

    /**
     * 初始化分片直传（大文件/视频）
     * <p>
     * 返回对象 Key、uploadId、分片大小与分片总数；前端按分片大小切片后
     * 调用 {@code /multipart/parts} 申请分片 URL。
     */
    @PostMapping("/multipart/init")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<MultipartInitVo>> initMultipart(@Valid @RequestBody MultipartInitDto dto) {
        Long userId = SecurityUtils.getCurrentUserId();
        return ResponseEntity.ok(DraftApiStatus.SUCCESS.response(chunkedUploadService.init(userId, dto)));
    }

    /**
     * 批量申请分片上传 URL
     */
    @PostMapping("/multipart/parts")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<List<MultipartPartVo>>> presignMultipartParts(
            @Valid @RequestBody MultipartPartsDto dto) {
        Long userId = SecurityUtils.getCurrentUserId();
        return ResponseEntity.ok(DraftApiStatus.SUCCESS.response(chunkedUploadService.signParts(userId, dto)));
    }

    /**
     * 提交分片清单，完成分片上传
     *
     * @return 最终对象 Key，可直接放进 {@code DraftDto.resourcesPath}
     */
    @PostMapping("/multipart/complete")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<String>> completeMultipart(@Valid @RequestBody MultipartCompleteDto dto) {
        Long userId = SecurityUtils.getCurrentUserId();
        return ResponseEntity.ok(DraftApiStatus.SUCCESS.response(chunkedUploadService.complete(userId, dto)));
    }

    /**
     * 放弃分片上传，释放已上传的分片
     */
    @PostMapping("/multipart/abort")
    @PreAuthorize("hasAnyRole('USER', 'OFFICER')")
    public ResponseEntity<ApiResult<Void>> abortMultipart(@Valid @RequestBody MultipartAbortDto dto) {
        Long userId = SecurityUtils.getCurrentUserId();
        chunkedUploadService.abort(userId, dto);
        return ResponseEntity.ok(DraftApiStatus.SUCCESS.response());
    }
}
