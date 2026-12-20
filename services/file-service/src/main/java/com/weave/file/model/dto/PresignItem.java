package com.weave.file.model.dto;

import java.util.Map;

/**
 * 公开签发结果：一个文件的临时 Key 与上传 URL。
 *
 * @param objectName 临时对象 Key（{@code tmp/...}），上传成功后原样回传给业务服务确认
 * @param uploadUrl  预签名 PUT URL
 * @param method     HTTP 方法，固定 PUT
 * @param headers    浏览器必须原样带回的请求头（Content-Type 参与签名）
 * @param expiresIn  有效期（秒）
 */
public record PresignItem(String objectName, String uploadUrl, String method,
                          Map<String, String> headers, int expiresIn) {
}
