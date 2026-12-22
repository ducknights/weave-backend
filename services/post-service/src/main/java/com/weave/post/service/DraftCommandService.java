package com.weave.post.service;

import com.weave.post.model.dto.DraftDto;

import java.util.List;

/**
 * 草稿与审核的命令侧：草稿 CRUD、提交审核、审核通过/驳回，以及资源转正。
 * <p>
 * 与 {@link PostCommandService} 的分工：本接口只处理**未发布**的内容（DRAFT/PENDING/REJECTED），
 * 已发布内容（PUBLIC/HIDDEN/DELETED）的编辑、隐藏、恢复、删除走帖子命令。
 * 两者共用同一个 Post 聚合与状态机，区别只在受理的状态范围与报错码。
 */
public interface DraftCommandService {

    /**
     * 把前端直传到 {@code tmp/} 的对象转正为正式 Key，返回可直接落库的 Key 列表。
     * <p>
     * <b>必须在数据库事务之外调用</b>：转正会复制对象（最大 200MB），不能占着连接做 IO。
     * {@link #saveDraft} / {@link #updateDraft} 假定入参已经是正式 Key。
     */
    List<String> resolve(Long userId, List<String> objectNames);

    /**
     * 保存草稿：插入一行 post（status=DRAFT），返回的 postId 即草稿 ID。
     */
    Long saveDraft(Long userId, DraftDto draftDto);

    /**
     * 更新草稿：仅 DRAFT / REJECTED 可编辑；被驳回稿编辑时经 REVISE 回到 DRAFT。
     */
    void updateDraft(Long draftId, Long userId, DraftDto draftDto);

    /**
     * 删除尚未发布的草稿：物理删除内容行与资源行。
     */
    void deleteDraft(Long draftId, Long userId);

    /**
     * 提交审核：DRAFT / REJECTED → PENDING。
     */
    void submitForReview(Long draftId, Long userId);

    /**
     * 审核通过并发布：PENDING → PUBLIC，同一行原地更新，不新建帖子。
     */
    void approve(Long draftId, Long reviewerId, String remark);

    /**
     * 审核驳回：PENDING → REJECTED。
     */
    void reject(Long draftId, Long reviewerId, String remark);
}