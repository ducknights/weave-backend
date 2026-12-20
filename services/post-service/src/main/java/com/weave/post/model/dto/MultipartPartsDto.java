package com.weave.post.model.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 批量申请分片上传 URL 的请求体。
 * <p>
 * 分片号从 1 开始，一次最多申请 {@code weave.file.direct-upload.max-parts-per-batch} 个，
 * 避免单次响应携带过多签名 URL。
 */
@Data
public class MultipartPartsDto {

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
     * 需要签名的分片序号，从 1 开始
     */
    @NotEmpty(message = "分片序号列表不能为空")
    private List<@NotNull(message = "分片序号不能为空")
            @Min(value = 1, message = "分片序号从 1 开始") Integer> partNumbers;
}
