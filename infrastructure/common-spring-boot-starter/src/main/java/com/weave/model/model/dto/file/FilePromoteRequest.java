package com.weave.model.model.dto.file;

import java.util.List;

/**
 * 转正（promote）请求：把 {@code tmp/} 下的临时对象搬到正式 Key。
 * <p>
 * 只允许服务间调用；{@code userId} 由调用方在本地鉴权后传入，
 * file-service 用它与 Key 前缀共同判定归属，不接受客户端直传。
 * <p>
 * 转正与"用途"无关：Key 布局只有一种，转正就是去掉 {@code tmp/}。
 *
 * @param userId      调用方已鉴权的用户 ID
 * @param objectNames 待转正的临时对象 Key 列表（必须是 {@code tmp/} 前缀）
 */
public record FilePromoteRequest(Long userId, List<String> objectNames) {
}
