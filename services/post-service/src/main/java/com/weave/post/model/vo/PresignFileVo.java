package com.weave.post.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 单个文件的上传预签名信息。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PresignFileVo {

    /**
     * 最终对象 Key，保存草稿时放进 resPath
     */
    private String objectName;

    /**
     * 预签名上传 URL
     */
    private String uploadUrl;

    /**
     * 上传时必须原样携带的请求头（Content-Type 已参与签名）
     */
    private Map<String, String> headers;

    /**
     * URL 有效期（秒）
     */
    private long expiresIn;
}
