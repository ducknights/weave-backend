package com.weave.post.feign;

import com.weave.post.feign.fallback.UploadFeignClientFallbackFactory;
import com.weave.model.model.dto.file.FilePresignItem;
import com.weave.model.model.dto.file.FilePresignRequest;
import com.weave.model.model.dto.file.MultipartAbortRequest;
import com.weave.model.model.dto.file.MultipartCompleteRequest;
import com.weave.model.model.dto.file.MultipartInitRequest;
import com.weave.model.model.dto.file.MultipartInitResult;
import com.weave.model.model.dto.file.MultipartPartItem;
import com.weave.model.model.dto.file.MultipartPartsRequest;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/**
 * 调用 file-service 的签发接口。
 * <p>
 * 只有「签发」走这里；归属校验、登记表、孤儿清理、保存草稿时的 stat 校验都在本服务本地完成，
 * 因此 saveDraft 的事务里不会有跨服务调用。
 */
@FeignClient(name = "file-service",
        path = "/internal/file",
        configuration = UploadFeignConfig.class,
        fallbackFactory = UploadFeignClientFallbackFactory.class)
public interface UploadFeignClient {

    /**
     * 申请单次 PUT 直传 URL
     */
    @PostMapping("/presign")
    List<FilePresignItem> presign(@RequestBody FilePresignRequest request);

    /**
     * 初始化分片上传
     */
    @PostMapping("/multipart/init")
    MultipartInitResult initMultipart(@RequestBody MultipartInitRequest request);

    /**
     * 批量申请分片 URL
     */
    @PostMapping("/multipart/parts")
    List<MultipartPartItem> signParts(@RequestBody MultipartPartsRequest request);

    /**
     * 提交分片清单
     */
    @PostMapping("/multipart/complete")
    String completeMultipart(@RequestBody MultipartCompleteRequest request);

    /**
     * 放弃分片上传
     */
    @PostMapping("/multipart/abort")
    void abortMultipart(@RequestBody MultipartAbortRequest request);
}
