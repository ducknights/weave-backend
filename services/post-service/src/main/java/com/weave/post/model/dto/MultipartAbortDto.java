package com.weave.post.model.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 放弃分片上传的请求体。
 */
@Data
public class MultipartAbortDto {

    /**
     * 初始化分片上传时返回的对象 Key
     */
    @NotBlank(message = "对象 Key 不能为空")
    private String objectName;

    /**
     * 初始化分片上传时返回的 uploadId
     */
    @NotBlank(message = "uploadId 不能为空")
    private String uploadId;
}
