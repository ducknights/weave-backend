package com.weave.file.model.dto;

import java.util.Map;

/**
 * 单个分片的签名结果。
 *
 * @param partNumber 分片号（从 1 开始）
 * @param uploadUrl  预签名分片 URL
 * @param method     HTTP 方法，固定 PUT
 * @param headers    额外请求头（分片不绑定 Content-Type，当前为空）
 * @param expiresIn  有效期（秒）
 */
public record MultipartPartVo(int partNumber, String uploadUrl, String method,
                              Map<String, String> headers, int expiresIn) {
}
