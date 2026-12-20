package com.weave.post.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.weave.post.model.dto.PostDto;
import com.weave.post.model.entity.Post;

/**
 * 已发布内容的命令侧：编辑、隐藏、恢复、删除与互动。
 * <p>
 * 草稿与审核（草稿 CRUD、提交、通过/驳回）在 {@link DraftCommandService}；
 * 两者共用同一个 Post 聚合与状态机，区别只在受理的状态范围。
 */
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
}