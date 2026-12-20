package com.weave.post.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 批量申请直传 URL 的请求体。
 */
@Data
public class PresignUploadDto {

    @NotEmpty(message = "文件列表不能为空")
    @Size(max = 9, message = "单次最多申请 9 个文件的上传 URL")
    private List<@NotBlank(message = "contentType 不能为空") String> contentTypes;
}
