package com.weave.post.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.weave.post.model.dto.DraftDto;
import com.weave.post.model.dto.PostDto;
import com.weave.post.model.entity.Post;

public interface PostCommandService extends IService<Post> {

    void updatePost(Long id, Long userId, PostDto postDto);

    void deletePost(Long id, Long userId);

    void hidePost(Long id, Long userId);

    void restorePost(Long id, Long userId);

    void addToHistory(Long id, Long userId);

    void like(Long userId, Long postId);

    void unLike(Long userId, Long postId);

    void collect(Long userId, Long postId);

    void unCollect(Long userId, Long postId);

    void updateStats(Long postId, String action);

    // ==================== 草稿/审核（同一个 Post 聚合的状态流转） ====================

    /**
     * 保存草稿：直接插入一行 post（status=DRAFT），返回的 postId 即草稿 ID，
     * 发布后保持同一个 ID 不变。
     */
    Long saveDraft(Long userId, DraftDto draftDto);

    /**
     * 更新草稿：仅 DRAFT / REJECTED 可编辑；被驳回稿编辑时经 REVISE 事件回到 DRAFT。
     */
    void updateDraft(Long draftId, Long userId, DraftDto draftDto);

    /**
     * 删除尚未发布的草稿：物理删除内容行与资源行，并把资源退回待清理。
     */
    void deleteDraft(Long draftId, Long userId);

    /**
     * 提交审核：DRAFT / REJECTED -> PENDING。
     */
    void submitForReview(Long draftId, Long userId);

    /**
     * 审核通过并发布：PENDING -> PUBLIC，同一行原地更新，不再插入新帖子。
     */
    void approve(Long draftId, Long reviewerId, String remark);

    /**
     * 审核驳回：PENDING -> REJECTED。
     */
    void reject(Long draftId, Long reviewerId, String remark);
}
