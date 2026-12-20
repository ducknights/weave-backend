package com.weave.post.bloom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.weave.post.mapper.PostMapper;
import com.weave.post.model.entity.Post;
import com.weave.post.model.enums.PostStatus;
import com.weave.redis.bloom.BloomProperties;
import com.weave.redis.bloom.BloomResource;
import com.weave.redis.bloom.BloomService;
import com.weave.redis.bloom.BloomSyncJob;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

/**
 * 帖子布隆过滤器的预热与对账。
 * <p>
 * 帖子是"按 ID 猜"的重灾区（{@code /api/post/{id}}），也是缓存穿透的第一入口。
 */
@Component
public class PostBloomSyncJob extends BloomSyncJob {

    private final PostMapper postMapper;

    public PostBloomSyncJob(BloomService bloomService, BloomProperties properties, PostMapper postMapper) {
        super(bloomService, properties);
        this.postMapper = postMapper;
    }

    @Override
    protected BloomResource resource() {
        return BloomResource.POST;
    }

    @Override
    protected List<Object> fetchPage(Object cursor, int limit) {
        // 合并后 post 表里还有草稿/审核中/驳回的行；Bloom 只登记“已是帖子”的 id（保持历史语义：
        // PUBLIC/HIDDEN/DELETED 都算，已删除的帖子在改动前就已被登记）。草稿 id 不提前放进来。
        LambdaQueryWrapper<Post> query = new LambdaQueryWrapper<Post>()
                .select(Post::getPostId)
                .in(Post::getStatus, PostStatus.PUBLIC, PostStatus.HIDDEN, PostStatus.DELETED);
        if (cursor != null) {
            query.gt(Post::getPostId, cursor);
        }
        query.orderByAsc(Post::getPostId).last("LIMIT " + limit);
        return toIds(postMapper.selectList(query));
    }

    @Override
    protected List<Object> fetchSince(Instant since, Object cursor, int limit) {
        LambdaQueryWrapper<Post> query = new LambdaQueryWrapper<Post>()
                .select(Post::getPostId)
                .in(Post::getStatus, PostStatus.PUBLIC, PostStatus.HIDDEN, PostStatus.DELETED)
                // 合并后 created_time 是草稿创建时间；对账“新成为帖子”的时间应看 published_time
                .gt(Post::getPublishedTime, LocalDateTime.ofInstant(since, ZoneId.systemDefault()));
        if (cursor != null) {
            query.gt(Post::getPostId, cursor);
        }
        query.orderByAsc(Post::getPostId).last("LIMIT " + limit);
        return toIds(postMapper.selectList(query));
    }

    private static List<Object> toIds(List<Post> posts) {
        return posts.stream()
                .map(Post::getPostId)
                .filter(Objects::nonNull)
                .map(id -> (Object) id)
                .toList();
    }
}
