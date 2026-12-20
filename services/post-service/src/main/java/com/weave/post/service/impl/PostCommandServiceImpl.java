package com.weave.post.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.weave.post.model.dto.DraftDto;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.FileObjectInfo;
import com.weave.post.service.DraftUploadService;
import com.weave.model.constant.NotificationType;
import com.weave.model.constant.PostOperation;
import com.weave.model.model.dto.NotificationMessageDto;
import com.weave.model.model.dto.PostActionMessageDto;
import com.weave.model.model.dto.PostSyncMessageDto;
import com.weave.model.model.dto.SearchDocumentDto;
import com.weave.model.util.AfterCommit;
import com.weave.model.util.CacheKeyUtil;
import com.weave.post.exception.BusinessException;
import com.weave.post.mapper.PostMapper;
import com.weave.post.mapper.PostResourceMapper;
import com.weave.post.model.constant.CacheSpec;
import com.weave.post.model.dto.PostDto;
import com.weave.post.model.entity.Post;
import com.weave.post.model.entity.PostResource;
import com.weave.post.model.enums.PostActionType;
import com.weave.post.model.enums.PostApiStatus;
import com.weave.post.model.enums.PostStateEvent;
import com.weave.post.model.enums.PostStatus;
import com.weave.post.service.PostCommandService;
import com.weave.post.service.PostStateMachineService;
import com.weave.rabbitmq.util.MQUtil;
import com.weave.redis.annotation.RedisCacheEvict;
import com.weave.redis.bloom.BloomResource;
import com.weave.redis.bloom.BloomService;
import com.weave.redis.constant.CacheKey;
import com.weave.redis.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Log4j2
@Service
@Transactional
@RequiredArgsConstructor
public class PostCommandServiceImpl extends ServiceImpl<PostMapper, Post> implements PostCommandService {

    /** 草稿领取锁的前缀：锁存在即表示该内容已被审核员领取 */
    private static final String CLAIM_LOCK_PREFIX = "draft:claim:";
    /** 领取锁持有 30 分钟，到期自动释放（防止审核员中途放弃导致草稿被永久占用） */
    private static final long CLAIM_LEASE_MINUTES = 30;

    /**
     * 占用“每个用户只能有一篇草稿”名额的状态。
     * 注意不能用 status != ARCHIVED：合并后同一张表里还有 PUBLIC/HIDDEN/DELETED 的已发布内容。
     */
    private static final Set<PostStatus> ACTIVE_DRAFT_STATUSES =
            EnumSet.of(PostStatus.DRAFT, PostStatus.PENDING, PostStatus.REJECTED);

    /** 允许通过草稿接口编辑的状态 */
    private static final Set<PostStatus> EDITABLE_DRAFT_STATUSES =
            EnumSet.of(PostStatus.DRAFT, PostStatus.REJECTED);

    /** 允许物理删除（从未发布过）的状态 */
    private static final Set<PostStatus> DELETABLE_DRAFT_STATUSES =
            EnumSet.of(PostStatus.DRAFT, PostStatus.PENDING, PostStatus.REJECTED);

    /** 已发布过、可通过帖子接口编辑/隐藏/删除的状态 */
    private static final Set<PostStatus> PUBLISHED_STATUSES =
            EnumSet.of(PostStatus.PUBLIC, PostStatus.HIDDEN);

    private final PostMapper postMapper;
    private final PostResourceMapper postResourceMapper;
    private final StringRedisTemplate redisTemplate;
    private final RedisUtil redisUtil;
    private final MQUtil mqUtil;
    private final PostStateMachineService stateMachineService;
    private final BloomService bloomService;
    private final DraftUploadService draftUploadService;
    private final RedissonClient redissonClient;

    // ==================== 已发布帖子 ====================

    /**
     * 更新帖子
     * <p>
     * 合并后草稿和已发布内容共用一张表：本接口只允许作者编辑已发布过的内容（PUBLIC/HIDDEN），
     * 草稿态必须走 /api/draft/{id} 的 updateDraft。已发布内容编辑保持现状：不重新送审、状态不变。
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
        if (post.getStatus() == PostStatus.DELETED) {
            throw new BusinessException(PostApiStatus.DELETED_POST_CANNOT_EDIT);
        }
        if (!PUBLISHED_STATUSES.contains(post.getStatus())) {
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        post.setTitle(postDto.getTitle());
        post.setContent(postDto.getContent());
        postMapper.updateById(post);

        // 发送同步消息
        AfterCommit.run(() -> sendPostSyncMessage(PostOperation.UPDATE, post));
        evictPostCachesAfterCommit(id);
    }

    /**
     * 删除帖子（状态机驱动: PUBLIC/HIDDEN -> DELETED，逻辑删除）
     */
    @Override
    @RedisCacheEvict(value = CacheKey.POST_HASH, key = "#id")
    public void deletePost(Long id, Long userId) {
        Post post = requireOwnedPost(id, userId);
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.DELETE);
        post.setStatus(newStatus);
        postMapper.updateById(post);

        AfterCommit.run(() -> sendPostSyncMessage(PostOperation.DELETE, post));
        evictPostCachesAfterCommit(id);
    }

    /**
     * 隐藏帖子: PUBLIC -> HIDDEN
     */
    @Override
    @RedisCacheEvict(value = CacheKey.POST_HASH, key = "#id")
    public void hidePost(Long id, Long userId) {
        Post post = requireOwnedPost(id, userId);
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.HIDE);
        post.setStatus(newStatus);
        postMapper.updateById(post);
        AfterCommit.run(() -> sendPostSyncMessage(PostOperation.HIDE, post));
        evictPostCachesAfterCommit(id);
    }

    /**
     * 恢复帖子: HIDDEN -> PUBLIC
     */
    @Override
    public void restorePost(Long id, Long userId) {
        Post post = requireOwnedPost(id, userId);
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.RESTORE);
        post.setStatus(newStatus);
        postMapper.updateById(post);
        AfterCommit.run(() -> sendPostSyncMessage(PostOperation.RESTORE, post));
        evictPostCachesAfterCommit(id);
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
        // 添加用户最近浏览（最近浏览功能用）- 用ZSet按时间排序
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
     */
    private void handlePostAction(Long userId, Long postId, PostActionType actionType) {
        handlePostAction(userId, postId, actionType, null);
    }

    /**
     * 通用帖子操作处理方法(增加、减少统计数)
     *
     * @param userId   操作者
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

    // ==================== 草稿 / 审核（同一 Post 聚合） ====================

    /**
     * 保存草稿：同一张 post 表、同一个 ID 贯穿全生命周期。
     */
    @Override
    public Long saveDraft(Long userId, DraftDto draftDto) {
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }
        // 只数未发布的草稿态；已发布内容也在这张表里，不能再用 "status != 已归档" 的方式数
        Long activeCount = postMapper.selectCount(new LambdaQueryWrapper<Post>()
                .eq(Post::getUserId, userId)
                .in(Post::getStatus, ACTIVE_DRAFT_STATUSES));
        if (activeCount != null && activeCount >= 1) {
            throw new BusinessException(DraftApiStatus.DRAFT_ALREADY_EXISTS);
        }

        List<String> resources = normalizeResources(draftDto.getResPath());
        // 直传对象落库前校验归属、存在性、大小与类型
        Map<String, FileObjectInfo> resourceInfos = draftUploadService.validateResources(userId, resources);
        Post post = Post.builder()
                .userId(userId)
                .clubId(draftDto.getClubId())
                .title(draftDto.getTitle())
                .content(draftDto.getContent())
                .status(PostStatus.DRAFT)
                .viewCount(0)
                .likeCount(0)
                .collectCount(0)
                .commentCount(0)
                .build();
        postMapper.insert(post);
        if (!CollectionUtils.isEmpty(resources)) {
            saveResources(post.getPostId(), resources, resourceInfos);
            // 标记为已被引用，清理任务不再处理
            draftUploadService.markReferenced(userId, resources, resourceInfos);
        }
        return post.getPostId();
    }

    /**
     * 更新草稿：只允许 DRAFT / REJECTED；被驳回稿编辑时经 REVISE 回 DRAFT 并清驳回备注。
     */
    @Override
    public void updateDraft(Long draftId, Long userId, DraftDto draftDto) {
        Post post = requireOwnedDraft(draftId, userId);
        if (!EDITABLE_DRAFT_STATUSES.contains(post.getStatus())) {
            throw new BusinessException(DraftApiStatus.PERMISSION_DENIED);
        }
        List<String> resources = normalizeResources(draftDto.getResPath());
        Map<String, FileObjectInfo> resourceInfos = draftUploadService.validateResources(userId, resources);
        List<String> oldResources = loadResources(draftId);

        post.setTitle(draftDto.getTitle());
        post.setContent(draftDto.getContent());
        post.setClubId(draftDto.getClubId());
        if (post.getStatus() == PostStatus.REJECTED) {
            PostStatus target = stateMachineService.sendEvent(post, PostStateEvent.REVISE);
            post.setStatus(target);
            post.setReviewRemark(null);
        }
        postMapper.updateById(post);
        // 覆盖式更新资源（统一写 post_resource）
        replaceResources(draftId, resources, resourceInfos);
        draftUploadService.markReferenced(userId, resources, resourceInfos);
        // 被移除的草稿资源退回待清理
        List<String> removed = oldResources.stream()
                .filter(path -> !resources.contains(path))
                .toList();
        draftUploadService.markUnreferenced(userId, removed);
    }

    /**
     * 删除尚未发布的草稿：物理删除内容行与资源行，资源退回待清理。
     */
    @Override
    public void deleteDraft(Long draftId, Long userId) {
        Post post = requireOwnedDraft(draftId, userId);
        if (!DELETABLE_DRAFT_STATUSES.contains(post.getStatus())) {
            // 已发布/已删除的内容不能经草稿接口删除，必须走 DELETE /api/post/{id}
            throw new BusinessException(DraftApiStatus.PERMISSION_DENIED);
        }
        draftUploadService.markUnreferenced(userId, loadResources(draftId));
        deleteResources(draftId);
        postMapper.deleteById(draftId);
    }

    /**
     * 提交草稿审核
     */
    @Override
    public void submitForReview(Long draftId, Long userId) {
        Post post = requireOwnedDraft(draftId, userId);
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.SUBMIT);
        post.setStatus(newStatus);
        postMapper.updateById(post);
    }

    /**
     * 审核通过并发布。
     * <p>
     * 合并前是“状态机 PENDING→APPROVED → 另插一行 post → 草稿改 ARCHIVED”；
     * 现在只做一次状态转换：同一行 PENDING→PUBLIC，回写审核信息与发布时间。
     * 不再插入新帖子、不再复制资源，因此 draftId == postId。
     */
    @Override
    public void approve(Long draftId, Long reviewerId, String remark) {
        Post post = requirePost(draftId);
        PostStatus approved = stateMachineService.sendEvent(post, PostStateEvent.APPROVE);
        post.setStatus(approved);
        post.setReviewerId(reviewerId);
        post.setReviewRemark(remark);
        post.setPublishedTime(LocalDateTime.now());
        postMapper.updateById(post);

        // 新内容变为可见：事务提交后登记 Bloom、发 ES 同步、发通知、清详情缓存
        bloomService.markCreated(BloomResource.POST, post.getPostId());
        AfterCommit.run(() -> sendPostSyncMessage(PostOperation.PUBLISH, post));
        evictPostCachesAfterCommit(post.getPostId());
        // 释放领取锁，避免草稿重回待审核时被这条残留的锁挡住（锁可能由其他线程持有，需强制释放）
        getClaimLock(draftId).forceUnlock();
        sendAuditNotification(post,
                "你的投稿《" + safeTitle(post) + "》已通过审核并发布",
                "{\"draftId\":" + draftId + ",\"postId\":" + post.getPostId() + "}");
        log.info("内容审核通过并已发布: postId={}, userId={}", draftId, post.getUserId());
    }

    /**
     * 审核驳回
     */
    @Override
    public void reject(Long draftId, Long reviewerId, String remark) {
        Post post = requirePost(draftId);
        PostStatus rejected = stateMachineService.sendEvent(post, PostStateEvent.REJECT);
        post.setStatus(rejected);
        post.setReviewerId(reviewerId);
        post.setReviewRemark(remark);
        postMapper.updateById(post);
        // 释放领取锁，允许该草稿重新进入领取流程（锁可能由其他线程持有，需强制释放）
        getClaimLock(draftId).forceUnlock();
        String content = "你的投稿《" + safeTitle(post) + "》已被驳回"
                + (StringUtils.hasText(post.getReviewRemark()) ? "：" + post.getReviewRemark() : "");
        sendAuditNotification(post, content, "{\"draftId\":" + draftId + "}");
    }

    /**
     * 发送审核结果通知。
     * <p>
     * 事务提交后再发：审核结果是“状态机 + 发布”同一事务，
     * 万一回滚，通知不能先跑到用户那里。
     */
    private void sendAuditNotification(Post post, String content, String payload) {
        if (post == null || post.getUserId() == null) {
            return;
        }
        NotificationMessageDto message = NotificationMessageDto.builder()
                .toUserId(post.getUserId())
                .type(NotificationType.SYSTEM)
                .bizType("DRAFT")
                .bizId(post.getPostId())
                .title(post.getTitle())
                .content(content)
                .payload(payload)
                .build();
        AfterCommit.run(() -> mqUtil.sendNotification(message));
    }

    /**
     * 标题可能为空（用户只填了正文），文案里给个兜底
     */
    private String safeTitle(Post post) {
        return StringUtils.hasText(post.getTitle()) ? post.getTitle() : "无标题投稿";
    }

    /**
     * 草稿的领取锁，锁存在即表示该草稿已被审核员领取
     */
    private RLock getClaimLock(Long draftId) {
        return redissonClient.getLock(CacheKeyUtil.buildLockKey(CLAIM_LOCK_PREFIX + draftId));
    }

    /**
     * 根据 ID 获取草稿态的 Post，不存在则抛 DRAFT_NOT_FOUND
     */
    private Post requirePost(Long draftId) {
        Post post = postMapper.selectById(draftId);
        if (post == null) {
            throw new BusinessException(DraftApiStatus.DRAFT_NOT_FOUND);
        }
        return post;
    }

    /**
     * 根据 ID 获取属于该用户的草稿态 Post
     */
    private Post requireOwnedDraft(Long draftId, Long userId) {
        Post post = requirePost(draftId);
        if (!post.getUserId().equals(userId)) {
            throw new BusinessException(DraftApiStatus.PERMISSION_DENIED);
        }
        return post;
    }

    /**
     * 已发布帖子的归属校验（帖子接口的报错码与草稿接口不同，单独保留）
     */
    private Post requireOwnedPost(Long postId, Long userId) {
        Post post = postMapper.selectById(postId);
        if (post == null) {
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        if (!post.getUserId().equals(userId)) {
            throw new BusinessException(PostApiStatus.PERMISSION_DENIED);
        }
        return post;
    }

    /**
     * 保存资源（统一 post_resource，带草稿资源的元数据）
     */
    private void saveResources(Long postId, List<String> resourcePaths, Map<String, FileObjectInfo> resourceInfos) {
        for (String path : resourcePaths) {
            FileObjectInfo info = resourceInfos == null ? null : resourceInfos.get(path);
            PostResource resource = PostResource.builder()
                    .postId(postId)
                    .resourcePath(path)
                    .fileSize(info == null ? null : info.size())
                    .contentType(info == null ? null : info.contentType())
                    .build();
            postResourceMapper.insert(resource);
        }
    }

    /**
     * 覆盖式替换资源
     */
    private void replaceResources(Long postId, List<String> resources, Map<String, FileObjectInfo> resourceInfos) {
        deleteResources(postId);
        saveResources(postId, resources, resourceInfos);
    }

    private void deleteResources(Long postId) {
        postResourceMapper.delete(new LambdaQueryWrapper<PostResource>()
                .eq(PostResource::getPostId, postId));
    }

    /**
     * 过滤空路径
     */
    private List<String> normalizeResources(List<String> resources) {
        if (CollectionUtils.isEmpty(resources)) {
            return List.of();
        }
        return resources.stream()
                .filter(StringUtils::hasText)
                .toList();
    }

    /**
     * 加载内容资源（草稿与已发布共用 post_resource）
     */
    private List<String> loadResources(Long postId) {
        return postResourceMapper.selectByPostIds(List.of(postId)).stream()
                .map(PostResource::getResourcePath)
                .toList();
    }

    /**
     * 清掉该内容 id 的详情缓存与计数缓存。
     * <p>
     * 合并后草稿 id 与帖子 id 是同一个：如果草稿期间有人按帖子查过并缓存了空占位对象，
     * 审核通过后必须把 post:detail:{id} 一并清掉，否则会一直 404 到缓存过期。
     * 注册到事务提交后执行，避免并发请求在提交前又把旧值读进缓存。
     */
    private void evictPostCachesAfterCommit(Long postId) {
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
        // 发送消息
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
