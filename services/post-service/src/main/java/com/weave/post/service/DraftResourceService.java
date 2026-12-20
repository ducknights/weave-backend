package com.weave.post.service;

import java.util.List;

/**
 * 草稿资源确认：把前端直传到 {@code tmp/} 的对象转正为正式 Key。
 * <p>
 * 这里不做类型/大小校验——那是签发侧（file-service）的职责，业务服务不再维护第二份真相，
 * 也就不需要任何上传相关配置。
 */
public interface DraftResourceService {

    /**
     * 把一批对象 Key 转正，返回可直接落库的正式 Key（顺序与入参一致）。
     * <p>
     * {@code tmp/} 开头的 Key 交给 file-service 转正（幂等）；已经是正式 Key 的沿用原值
     * （重复保存/编辑时前端可能回传上一次保存后的 Key）。
     *
     * @param userId      当前用户
     * @param objectNames 前端传来的对象 Key
     * @return 正式 Key 列表
     */
    List<String> resolve(Long userId, List<String> objectNames);
}