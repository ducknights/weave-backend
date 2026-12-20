package com.weave.post.service;

import com.weave.post.model.vo.FileObjectInfo;

import java.util.List;
import java.util.Map;

/**
 * 草稿资源确认服务：把前端直传到 {@code tmp/} 的对象"转正"为正式 Key，并维护引用记录。
 */
public interface DraftResourceService {

    /**
     * 确认一批资源：
     * <ol>
     *   <li>{@code tmp/} Key → 调用 file-service 转正为正式 Key（幂等）；</li>
     *   <li>已经处于正式前缀的 Key 直接沿用（重复保存、旧数据）；</li>
     *   <li>逐个 stat 校验存在性、归属、类型与大小，不合规的对象直接删除；</li>
     *   <li>为**本次新转正**的对象登记一条 PENDING 引用记录。</li>
     * </ol>
     * <p>
     * 这个方法刻意**不在事务里**：转正要复制对象（最大 200MB），不能占着数据库连接做 IO。
     * 调用方先调它拿到正式 Key，再在本地事务里落库并调用 {@link #markReferenced}。
     *
     * @param userId      当前用户
     * @param objectNames 前端传来的对象 Key（可能混有 tmp/ Key 与正式 Key）
     * @return 正式 Key 列表（顺序与入参一致）及每个 Key 的元信息
     */
    ResolvedResources resolve(Long userId, List<String> objectNames);

    /**
     * 把已被引用的对象标记为 REFERENCED（必须在落库的同一事务里调用）。
     */
    void markReferenced(Long userId, List<String> finalObjectNames, Map<String, FileObjectInfo> infos);

    /**
     * 把不再被引用的对象退回 PENDING，交给清理任务在保留期后删除。
     */
    void markUnreferenced(Long userId, List<String> finalObjectNames);

    /**
     * 清理超过保留期仍未被引用的已转正对象；返回清理数量。
     */
    int cleanupExpired();

    /**
     * 确认结果：正式 Key 与元信息。
     *
     * @param objectNames 正式 Key 列表，可直接写入 post_resource
     * @param infos       正式 Key → 元信息（用于填 file_size / content_type）
     */
    record ResolvedResources(List<String> objectNames, Map<String, FileObjectInfo> infos) {

        public static ResolvedResources empty() {
            return new ResolvedResources(List.of(), Map.of());
        }
    }
}
