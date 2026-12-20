package com.weave.post.model.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 单个分片的上传结果，由浏览器从 PUT 响应头 {@code ETag} 取得。
 */
@Data
public class MultipartPartDto {

    /**
     * 分片序号，从 1 开始
     */
    @NotNull(message = "分片序号不能为空")
    @Min(value = 1, message = "分片序号从 1 开始")
    private Integer partNumber;

    /**
     * 分片 ETag，取自分片 PUT 的响应头（带双引号与否都可以，服务端会归一化）
     */
    @NotBlank(message = "分片 ETag 不能为空")
    private String etag;
}
