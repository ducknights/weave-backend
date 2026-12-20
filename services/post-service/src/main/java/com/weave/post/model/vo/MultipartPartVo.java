package com.weave.post.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 单个分片的上传信息。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MultipartPartVo {

    /**
     * 分片序号，从 1 开始
     */
    private int partNumber;

    /**
     * 分片上传 URL（PUT，已把 uploadId 与 partNumber 纳入签名）
     */
    private String uploadUrl;

    /**
     * 上传方法，固定为 PUT
     */
    private String method;

    /**
     * 上传时必须原样携带的请求头（分片不绑定 Content-Type，通常为空）
     */
    private Map<String, String> headers;

    /**
     * URL 有效期（秒）
     */
    private long expiresIn;
}