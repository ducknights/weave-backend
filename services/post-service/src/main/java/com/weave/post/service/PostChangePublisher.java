package com.weave.post.service;

import com.weave.model.constant.PostOperation;
import com.weave.model.model.dto.PostSyncMessageDto;
import com.weave.model.model.dto.SearchDocumentDto;
import com.weave.model.util.AfterCommit;
import com.weave.model.util.CacheKeyUtil;
import com.weave.post.model.constant.CacheSpec;
import com.weave.post.model.entity.Post;
import com.weave.rabbitmq.util.MQUtil;
import com.weave.redis.bloom.BloomResource;
import com.weave.redis.bloom.BloomService;
import com.weave.redis.constant.CacheKey;
import com.weave.redis.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

/**
 * 内容变更的对外广播：搜索索引同步、详情缓存失效、Bloom 登记。
 * <p>
 * 草稿命令（发布）与已发布命令（编辑/隐藏/删除）都需要这三件事，抽出来避免两个命令服务各写一份；
 * 它们都是"事务提交后才生效"的副作用，因此每个方法内部都走 {@link AfterCommit}。
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class PostChangePublisher {

    private final MQUtil mqUtil;
    private final RedisUtil redisUtil;
    private final BloomService bloomService;

    /**
     * 登记"这个 id 已成为帖子"，供网关的布隆过滤器判断存在性。
     * <p>
     * {@link BloomService#markCreated} 自己会在事务中推迟到提交后，这里不必再包一层。
     */
    public void markCreated(Long postId) {
        bloomService.markCreated(BloomResource.POST, postId);
    }

    /**
     * 事务提交后同步搜索索引
     */
    public void syncSearchAfterCommit(String operation, Post post) {
        AfterCommit.run(() -> syncSearch(operation, post));
    }

    /**
     * 同步搜索索引（已在事务外时直接调用）
     */
    public void syncSearch(String operation, Post post) {
        SearchDocumentDto document = SearchDocumentDto.builder()
                .id(post.getPostId())
                .title(post.getTitle())
                .content(post.getContent())
                .build();
        mqUtil.sendToES(PostSyncMessageDto.builder()
                .operation(operation)
                .data(document)
                .build());
    }

    /**
     * 清掉该 id 的详情缓存与计数缓存。
     * <p>
     * 草稿 id 与帖子 id 是同一个：如果草稿期间有人按帖子查过并缓存了空占位对象，
     * 审核通过后必须把 <code>post:detail:{id}</code> 一并清掉，否则会一直 404 到缓存过期。
     * 注册到事务提交后执行，避免并发请求在提交前又把旧值读进缓存。
     */
    public void evictAfterCommit(Long postId) {
        AfterCommit.run(() -> {
            try {
                redisUtil.delete(CacheKeyUtil.buildCacheKey(CacheKey.POST_HASH, postId));
                redisUtil.delete(CacheKeyUtil.buildCacheKey(CacheSpec.PostHash.POST_DETAIL, postId));
            } catch (Exception e) {
                log.warn("清理帖子缓存失败（不影响主流程）: postId={}", postId, e);
            }
        });
    }

    /**
     * 发布动作的完整广播：登记 Bloom → 同步搜索 → 清缓存
     */
    public void published(Post post) {
        markCreated(post.getPostId());
        syncSearchAfterCommit(PostOperation.PUBLISH, post);
        evictAfterCommit(post.getPostId());
    }
}