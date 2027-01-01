package com.weave.post.service;

import com.weave.post.model.dto.DraftDto;

import java.util.List;

public interface DraftCommandService {

    /**
     * 把前端直传到 tmp/ 的对象转正为正式 Key，返回可直接落库的 Key 列表。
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
