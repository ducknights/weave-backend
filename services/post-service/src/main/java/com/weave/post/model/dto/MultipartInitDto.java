package com.weave.post.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 初始化分片上传的请求体。
 * <p>
 * 与单次直传一致，客户端只能声明类型/大小，对象 Key 与扩展名由服务端生成。
 * {@code size} 用于计算分片大小与数量，真正的大小以 MinIO 中的实际字节数为准。
 */
@Data
public class MultipartInitDto {

    /**
     * 文件 MIME 类型，例如 video/mp4
     */
    @NotBlank(message = "文件类型不能为空")
    private String contentType;

    /**
     * 文件大小（字节）
     */
    @NotNull(message = "文件大小不能为空")
    @Positive(message = "文件大小必须大于 0")
    private Long size;
}
