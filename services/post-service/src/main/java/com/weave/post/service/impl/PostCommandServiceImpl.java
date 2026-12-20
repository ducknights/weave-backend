package com.weave.post.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.weave.post.exception.BusinessException;
import com.weave.post.mapper.PostMapper;
import com.weave.post.mapper.PostResourceMapper;
import com.weave.post.model.enums.PostApiStatus;
import com.weave.post.model.enums.PostStatus;
import com.weave.post.service.PostStateMachineService;
import com.weave.redis.annotation.RedisCacheEvict;
import com.weave.redis.bloom.BloomResource;
import com.weave.redis.bloom.BloomService;
import com.weave.redis.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import com.weave.redis.constant.CacheKey;
import com.weave.model.util.CacheKeyUtil;
import com.weave.model.util.AfterCommit;
import com.weave.model.constant.NotificationType;
import com.weave.model.model.dto.NotificationMessageDto;
import com.weave.model.constant.PostOperation;
import com.weave.model.model.dto.SearchDocumentDto;
import com.weave.model.model.dto.PostActionMessageDto;
import com.weave.model.model.dto.PostSyncMessageDto;
import com.weave.post.model.dto.DraftPublishMessageDto;
import com.weave.post.model.dto.PostDto;
import com.weave.post.model.entity.Post;
import com.weave.post.model.entity.PostResource;
import com.weave.post.model.enums.PostActionType;
import com.weave.post.model.enums.PostStateEvent;
import com.weave.post.service.PostCommandService;
import com.weave.rabbitmq.util.MQUtil;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Log4j2
@Service
@Transactional
@RequiredArgsConstructor
public class PostCommandServiceImpl extends ServiceImpl<PostMapper, Post> implements PostCommandService {

    private final PostMapper postMapper;
    private final PostResourceMapper postResourceMapper;
    private final StringRedisTemplate redisTemplate;
    private final RedisUtil redisUtil;
    private final MQUtil mqUtil;
    private final PostStateMachineService stateMachineService;
    private final BloomService bloomService;

    /**
     * 由草稿审核通过直接创建已发布帖子（初始状态: PUBLIC）
     * <p>
     * 合并前这里是 MQ 消费者：发布成功后再发一条回执给 draft-service。
     * 现在草稿与帖子同库同事务，直接返回 postId 由调用方回写归档，回执链路已删除。
     */
    @Override
    public Long publishFromDraft(DraftPublishMessageDto message) {
        Post post = Post.builder()
                .userId(message.getUserId())
                .clubId(message.getClubId())
                .title(message.getTitle())
                .content(message.getContent())
                .status(PostStatus.PUBLIC)
                .viewCount(0)
                .likeCount(0)
                .collectCount(0)
                .commentCount(0)
                .build();

        postMapper.insert(post);
        Long postId = post.getPostId();
        // 事务提交后登记到布隆过滤器，回滚不会留下"存在"的记录
        bloomService.markCreated(BloomResource.POST, postId);
        if (message.getResources() != null) {
            for (String path : message.getResources()) {
                PostResource postResource = PostResource.builder()
                        .postId(postId)
                        .resourcePath(path)
                        .build();
                postResourceMapper.insert(postResource);
            }
        }
        // 发布后同步到搜索引擎（跨服务，仍然走 MQ）
        sendPostSyncMessage(PostOperation.PUBLISH, post);
        log.info("草稿发布完成: draftId={}, postId={}", message.getDraftId(), postId);
        return postId;
    }

    /**
     * 更新帖子
     */
    @Override
    @RedisCacheEvict(value = CacheKey.POST_HASH, key = "#id")
    public void updatePost(Long id, Long userId, PostDto postDto) {
        Post post = postMapper.selectById(id);
        if (post == null) {
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        if (!post.getUserId().equals(userId)) {
            throw new BusinessException(PostApiStatus.PERMISSION_DENIED);
        }
        post.setTitle(postDto.getTitle());
        post.setContent(postDto.getContent());
        postMapper.updateById(post);

        // 发送同步消息
        sendPostSyncMessage(PostOperation.UPDATE, post);
    }

    /**
     * 删除帖子（状态机驱动: 任意状态 -> DELETED，逻辑删除）
     */
    @Override
    @RedisCacheEvict(value = CacheKey.POST_HASH, key = "#id")
    public void deletePost(Long id, Long userId) {
        Post post = postMapper.selectById(id);
        if (post == null) {
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        if (!post.getUserId().equals(userId)) {
            throw new BusinessException(PostApiStatus.PERMISSION_DENIED);
        }
        // 状态机驱动: 转为 DELETED 状态
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.DELETE);
        post.setStatus(newStatus);
        postMapper.updateById(post);

        // 发送同步消息
        sendPostSyncMessage(PostOperation.DELETE, post);
    }

    /**
     * 隐藏帖子: PUBLIC -> HIDDEN
     */
    @Override
    @RedisCacheEvict(value = CacheKey.POST_HASH, key = "#id")
    public void hidePost(Long id, Long userId) {
        Post post = postMapper.selectById(id);
        if (post == null) {
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        if (!post.getUserId().equals(userId)) {
            throw new BusinessException(PostApiStatus.PERMISSION_DENIED);
        }
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.HIDE);
        post.setStatus(newStatus);
        postMapper.updateById(post);
        // 发送同步消息
        sendPostSyncMessage(PostOperation.HIDE, post);
    }

    /**
     * 恢复帖子: HIDDEN -> PUBLIC
     */
    @Override
    public void restorePost(Long id, Long userId) {
        Post post = postMapper.selectById(id);
        if (post == null) {
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        if (!post.getUserId().equals(userId)) {
            throw new BusinessException(PostApiStatus.PERMISSION_DENIED);
        }
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.RESTORE);
        post.setStatus(newStatus);
        postMapper.updateById(post);
        sendPostSyncMessage(PostOperation.RESTORE, post);
    }

    /**
     * 添加到历史记录
     */
    @Override
    public void addToHistory(Long userId, Long postId) {
        // 参数检查
        if (userId == null || postId == null) return;
        // 增加帖子的浏览次数
        handlePostAction(userId, postId, PostActionType.VIEW);
        // 添加用户最近浏览（最近浏览功能用）- 使用ZSet按时间排序
        String userCacheKey = CacheKeyUtil.buildCacheKey(CacheKey.USER_VIEWED_POSTS, userId);
        redisTemplate.opsForZSet().add(userCacheKey, String.valueOf(postId), System.currentTimeMillis());
        // 裁剪ZSet，最多保留最近1000条浏览记录，防止无限增长
        redisTemplate.opsForZSet().removeRange(userCacheKey, 0, -1001);
    }

    /**
     * 点赞帖子
     */
    @Override
    public void like(Long userId, Long postId) {
        // 校验帖子存在且状态允许交互
        Post post = validatePost(postId);
        // 检查是否已点赞：查用户点赞缓存集合
        String likedKey = CacheKeyUtil.buildCacheKey(CacheKey.USER_LIKED_POSTS, userId);
        if (Boolean.TRUE.equals(redisUtil.isMember(likedKey, postId))) {
            // 已点赞直接返回，避免重复计数
            return;
        }
        handlePostAction(userId, postId, PostActionType.LIKE, post.getUserId());
        // 点赞通知：与评论/关注/回复走同一条 notification.create 通道
        // （不再是 post.action 的第 4 条队列 —— 那条是 AUTO ack，落库失败会被静默丢弃）
        AfterCommit.run(() -> notifyLike(userId, postId, post.getUserId()));
    }

    /**
     * 点赞通知。
     * <p>
     * 走 {@code notification.create} 而不是复用 {@code post.action}：这条通道是
     * 手动 ACK + 死信，通知落库失败可以重放；而 post.action 的消费者是 AUTO，
     * 失败只记一条日志，用户永远收不到这条通知。
     * <p>
     * 自己赞自己直接跳过（通知域也会过滤，这里提前省一次消息）。
     */
    private void notifyLike(Long actorId, Long postId, Long authorId) {
        if (authorId == null || authorId.equals(actorId)) {
            return;
        }
        try {
            mqUtil.sendNotification(NotificationMessageDto.builder()
                    .toUserId(authorId)
                    .actorId(actorId)
                    .type(NotificationType.LIKE)
                    .bizType("POST")
                    .bizId(postId)
                    .payload("{\"postId\":" + postId + "}")
                    .build());
        } catch (Exception e) {
            // 通知失败不能影响点赞本身
            log.warn("发送点赞通知失败: postId={}, actorId={}", postId, actorId, e);
        }
    }

    /**
     * 取消点赞帖子
     */
    @Override
    public void unLike(Long userId, Long postId) {
        // 校验帖子存在且状态允许交互
        Post post = validatePost(postId);
        // 检查是否已点赞：查用户点赞缓存集合
        String likedKey = CacheKeyUtil.buildCacheKey(CacheKey.USER_LIKED_POSTS, userId);
        if (!Boolean.TRUE.equals(redisUtil.isMember(likedKey, postId))) {
            // 尚未点赞则直接返回，避免计数变负
            return;
        }
        handlePostAction(userId, postId, PostActionType.UNLIKE, post.getUserId());
    }

    /**
     * 收藏帖子
     */
    @Override
    public void collect(Long userId, Long postId) {
        // 校验帖子存在且状态允许交互
        Post post = validatePost(postId);
        // 检查是否已收藏
        String collectedKey = CacheKeyUtil.buildCacheKey(CacheKey.USER_COLLECTED_POSTS, userId);
        if (Boolean.TRUE.equals(redisUtil.isMember(collectedKey, postId))) {
            return;
        }
        handlePostAction(userId, postId, PostActionType.COLLECT, post.getUserId());
    }

    /**
     * 取消收藏帖子
     */
    @Override
    public void unCollect(Long userId, Long postId) {
        // 校验帖子存在且状态允许交互
        Post post = validatePost(postId);
        // 检查是否已收藏
        String collectedKey = CacheKeyUtil.buildCacheKey(CacheKey.USER_COLLECTED_POSTS, userId);
        if (!Boolean.TRUE.equals(redisUtil.isMember(collectedKey, postId))) {
            return;
        }
        handlePostAction(userId, postId, PostActionType.UNCOLLECT, post.getUserId());
    }

    /**
     * 通用帖子操作处理方法(增加、减少统计数)
     * @param userId 用户ID
     * @param postId 帖子ID
     * @param actionType 操作类型
     */
    private void handlePostAction(Long userId, Long postId, PostActionType actionType) {
        handlePostAction(userId, postId, actionType, null);
    }

    /**
     * 通用帖子操作处理方法(增加、减少统计数)
     * @param userId 操作者
     * @param postId 帖子ID
     * @param actionType 操作类型
     * @param authorId 帖子作者ID；点赞/收藏时传入，通知链路据此决定"该通知谁"
     */
    private void handlePostAction(Long userId, Long postId, PostActionType actionType, Long authorId) {
        // 更新帖子缓存
        String postCacheKey = CacheKeyUtil.buildCacheKey(CacheKey.POST_HASH, postId);
        long delta = actionType.isIncrement() ? 1 : -1;
        redisUtil.incrementHash(postCacheKey, actionType.getCacheField(), delta);
        // 发送消息到 MQ（异步处理用户行为）
        log.info("发送帖子行为消息: userId={}, postId={}, operation={}", userId, postId, actionType.getOperation());
        sendPostActionMessage(userId, postId, actionType.getOperation(), authorId);
    }

    /**
     * 获取允许交互的帖子：必须存在且是公开状态
     */
    private Post validatePost(Long postId) {
        Post post = postMapper.selectById(postId);
        if (post == null || post.getStatus() != PostStatus.PUBLIC) {
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        return post;
    }

    /**
     * 更新帖子统计信息
     */
    @Override
    public void updateStats(Long postId, String action) {
        switch (action) {
            case PostOperation.VIEW -> postMapper.increaseViewCount(postId); // 浏览次数不可能减少
            case PostOperation.LIKE -> postMapper.updateLikeCount(postId, 1);
            case PostOperation.UNLIKE -> postMapper.updateLikeCount(postId, -1);
            case PostOperation.COLLECT -> postMapper.updateCollectCount(postId, 1);
            case PostOperation.UNCOLLECT -> postMapper.updateCollectCount(postId, -1);
            case PostOperation.COMMENT -> postMapper.updateCommentCount(postId, 1);
            case PostOperation.DELETE_COMMENT -> postMapper.updateCommentCount(postId, -1);
            default -> log.warn("未知操作: {}", action);
        }
    }

    /**
     * 发送帖子同步消息
     */
    private void sendPostSyncMessage(String operation, Post data) {
        // 构造同步数据
        SearchDocumentDto searchDocumentDto = SearchDocumentDto.builder()
                .id(data.getPostId())
                .title(data.getTitle())
                .content(data.getContent())
                .build();
        // 构造消息
        PostSyncMessageDto message = PostSyncMessageDto.builder()
                .operation(operation)
                .data(searchDocumentDto)
                .build();
        mqUtil.sendToES(message);
    }

    /**
     * 发送帖子行为消息
     */
    private void sendPostActionMessage(Long userId, Long postId, String operation, Long authorId) {
        // 构造消息：authorId 让通知链路知道该通知谁，避免消费端反查帖子
        PostActionMessageDto message = PostActionMessageDto.builder()
                .userId(userId)
                .postId(postId)
                .action(operation)
                .authorId(authorId)
                .build();
        // 发送消息
        mqUtil.sendPostAction(message);
    }
}
