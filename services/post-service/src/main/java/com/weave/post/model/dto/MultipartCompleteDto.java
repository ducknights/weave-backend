package com.weave.post.model.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 完成分片上传的请求体。
 * <p>
 * {@code parts} 必须是本次上传的全部分片，序号不连续或 ETag 不匹配都会提交失败。
 */
@Data
public class MultipartCompleteDto {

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

    /**
     * 分片清单（序号 + ETag）
     */
    @Valid
    @NotEmpty(message = "分片清单不能为空")
    private List<@NotNull(message = "分片不能为空") MultipartPartDto> parts;
}
