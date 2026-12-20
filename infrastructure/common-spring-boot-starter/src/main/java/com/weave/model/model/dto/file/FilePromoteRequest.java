package com.weave.model.model.dto.file;

import java.util.List;

/**
 * 转正（promote）请求：把 {@code tmp/} 下的临时对象搬到该用途的正式前缀。
 * <p>
 * 只允许服务间调用；{@code userId} 由调用方（内容服务/用户服务）在本地鉴权后传入，
 * file-service 用它与 Key 前缀共同判定归属，不接受客户端直传。
 *
 * @param userId      调用方已鉴权的用户 ID
 * @param purpose     上传用途（决定正式前缀与 Key 布局）
 * @param objectNames 待转正的临时对象 Key 列表（必须是 {@code tmp/} 前缀）
 */
public record FilePromoteRequest(Long userId, UploadPurpose purpose, List<String> objectNames) {
}
