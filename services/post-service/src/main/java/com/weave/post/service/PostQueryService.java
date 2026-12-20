package com.weave.post.service;

import com.weave.model.model.dto.PostDetailVo;
import com.weave.post.model.vo.DraftVo;

import java.util.List;

public interface PostQueryService {
    List<PostDetailVo> getRecommendPosts(Long userId,Integer limit);

    List<PostDetailVo> getNewPosts(int page, int size);

    List<PostDetailVo> getHotPosts(int page, int size);

    List<PostDetailVo> clickForDetails(Long id, Long userId);

    List<PostDetailVo> getPostsByIds(List<Long> ids);

    List<PostDetailVo> getHiddenPostsByUserId(Long userId);

    List<PostDetailVo> getPostsByUser(Long userId);

    /**
     * 获取当前用户正在编辑的草稿（统一 post 表中 status=DRAFT 的那一行）
     */
    DraftVo getDraftDetail(Long userId);

    /**
     * 审核员抢占式领取一条待审核内容（status=PENDING），返回草稿视图
     */
    DraftVo claimPendingDraft(Long reviewerId);
}
