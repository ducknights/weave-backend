package com.weave.post.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.weave.model.util.CacheKeyUtil;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.DraftVo;
import com.weave.post.exception.BusinessException;
import com.weave.post.mapper.PostMapper;
import com.weave.post.mapper.PostResourceMapper;
import com.weave.post.model.enums.PostApiStatus;
import com.weave.post.model.enums.PostStatus;
import com.weave.post.repository.PostRepository;
import com.weave.post.model.entity.PostResource;
import com.weave.redis.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import com.weave.redis.constant.CacheKey;
import com.weave.model.model.dto.ClubBriefDto;
import com.weave.model.model.dto.PostDetailVo;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.post.feign.ClubFeignClient;
import com.weave.post.feign.RecommendFeignClient;
import com.weave.post.feign.UserFeignClient;
import com.weave.post.model.entity.Post;
import com.weave.post.service.PostCommandService;
import com.weave.post.service.PostQueryService;
import com.weave.security.util.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
@Log4j2
@RequiredArgsConstructor
public class PostQueryServiceImpl extends ServiceImpl<PostMapper, Post> implements PostQueryService {

    /** 草稿领取锁的前缀：锁存在即表示该内容已被审核员领取 */
    private static final String CLAIM_LOCK_PREFIX = "draft:claim:";
    /** 领取锁持有 30 分钟，到期自动释放（防止审核员中途放弃导致内容被永久占用） */
    private static final long CLAIM_LEASE_MINUTES = 30;

    /** 热门列表单页最大条数 */
    private static final int HOT_PAGE_MAX_SIZE = 50;
    /** 热门列表最多向推荐服务拉取的条数（与 recommend-service 的 MAX_LIMIT 对齐） */
    private static final int HOT_FETCH_MAX = 200;

    private final PostMapper postMapper;
    private final UserFeignClient userFeignClient;
    private final ClubFeignClient clubFeignClient;
    private final RecommendFeignClient recommendFeignClient;
    private final PostRepository postRepository;
    private final RedisUtil redisUtil;
    private final PostCommandService postCommandService;
    private final PostResourceMapper postResourceMapper;
    private final RedissonClient redissonClient;

    /**
     * 用户点击帖子详情
     */
    @Override
    public List<PostDetailVo> clickForDetails(Long id, Long userId) {
        // 从缓存或数据库获取帖子
        List<Post> posts = postRepository.getPostsFromCacheOrDb(List.of(id));
        if (posts.isEmpty() || posts.get(0) == null){
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        Post post = posts.get(0);
        // 增加用户浏览记录
        postCommandService.addToHistory(userId, id);
        // 增加返回的帖子浏览数
        post.setViewCount(post.getViewCount() + 1);
        // 转换为 PostDetailVo
        return convertToPostDetailVoList(List.of(post));
    }

    /**
     * 获取推荐帖子
     */
    @Override
    public List<PostDetailVo> getRecommendPosts(Long userId, Integer limit) {
        // 调用推荐服务获取推荐帖子ID列表
        List<Long> recommendPostIds = recommendFeignClient.getRecommendations(userId, limit);
        if (CollectionUtils.isEmpty(recommendPostIds)){
            throw new BusinessException(PostApiStatus.POST_NOT_FOUND);
        }
        // 根据ID列表批量获取帖子
        return getPostsByIds(recommendPostIds);
    }

    /**
     * 获取用户隐藏的帖子
     */
    @Override
    public List<PostDetailVo> getHiddenPostsByUserId(Long userId) {
        // 1，查询该用户隐藏的帖子（查询条件在 Service 层构建）
        LambdaQueryWrapper<Post> wrapper = new LambdaQueryWrapper<Post>()
                .eq(Post::getUserId, userId)
                .eq(Post::getStatus, PostStatus.HIDDEN);
        List<Post> posts = postMapper.selectList(wrapper);
        // 2，转换为 PostDetailVo
        return convertToPostDetailVoList(posts);
    }

    @Override
    public List<PostDetailVo> getPostsByUser(Long userId) {
        // 1，查询该用户**已发布且公开**的帖子。
        // 合并后同一张表还有草稿/审核中/驳回/隐藏/删除的行，公开接口必须显式限定 PUBLIC，否则会泄露草稿。
        LambdaQueryWrapper<Post> wrapper = new LambdaQueryWrapper<Post>()
                .eq(Post::getUserId, userId)
                .eq(Post::getStatus, PostStatus.PUBLIC);
        List<Post> posts = postMapper.selectList(wrapper);
        // 2，转换为 PostDetailVo
        return convertToPostDetailVoList(posts);
    }

    /**
     * 根据ID列表批量获取帖子
     */
    @Override
    public List<PostDetailVo> getPostsByIds(List<Long> ids) {
        // 从缓存或数据库获取帖子
        List<Post> posts = postRepository.getPostsFromCacheOrDb(ids);
        // 转换为 PostDetailVo
        return convertToPostDetailVoList(posts);
    }

    /**
     * 获取最新帖子
     */
    @Override
    public List<PostDetailVo> getNewPosts(int page, int size) {
        // 1，查询帖子
        Page<Post> pageParam = new Page<>(page, size);
        LambdaQueryWrapper<Post> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Post::getStatus, PostStatus.PUBLIC)
                .orderByDesc(Post::getPublishedTime);
        Page<Post> postPage = postMapper.selectPage(pageParam, wrapper);
        if (postPage.getRecords().isEmpty()){ throw new BusinessException(PostApiStatus.POST_NOT_FOUND); }
        // 2，转换为 PostDetailVo
        return convertToPostDetailVoList(postPage.getRecords());
    }

    /**
     * 获取热门帖子
     * <p>推荐服务只返回 TopN 列表，分页在这里用 subList 实现；
     * 页码/页大小做上限保护，避免深分页把 limit 放大成一次大查询。
     */
    @Override
    public List<PostDetailVo> getHotPosts(int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), HOT_PAGE_MAX_SIZE);
        long offset = (long) (safePage - 1) * safeSize;
        if (offset >= HOT_FETCH_MAX) {
            return List.of();
        }
        int start = (int) offset;
        int fetchLimit = Math.min(start + safeSize, HOT_FETCH_MAX);
        List<Long> hotPostIds = recommendFeignClient.getRecommendations(null, fetchLimit);
        if (CollectionUtils.isEmpty(hotPostIds) || hotPostIds.size() <= start) {
            return List.of();
        }
        // 跳过前start条，取本页
        int end = Math.min(start + safeSize, hotPostIds.size());
        List<Long> pageIds = hotPostIds.subList(start, end);
        // 已被删除/隐藏的帖子会被填充为空占位对象（createdTime 为 null），在转换前过滤掉，避免返回空白卡片
        List<Post> posts = postRepository.getPostsFromCacheOrDb(pageIds);
        List<Post> validPosts = posts.stream()
                .filter(post -> post.getCreatedTime() != null)
                .toList();
        return convertToPostDetailVoList(validPosts);
    }

    /**
     * 将 Post 列表转换为 PostDetailVo 列表
     */
    private List<PostDetailVo> convertToPostDetailVoList(List<Post> posts) {
        if (posts == null || posts.isEmpty()) {
            return List.of();
        }

        // 1，查询用户和社团信息
        Set<Long> userIds = new HashSet<>();
        Set<Long> clubIds = new HashSet<>();
        for (Post post : posts) {
            if (post.getUserId() != null) userIds.add(post.getUserId());
            if (post.getClubId() != null) clubIds.add(post.getClubId());
        }
        // 远程调用
        Map<Long, UserBriefDto> userMap = userIds.isEmpty() ? Collections.emptyMap() : userFeignClient.getUserInfosByIds(userIds);
        Map<Long, ClubBriefDto> clubMap = clubIds.isEmpty() ? Collections.emptyMap() : clubFeignClient.getClubInfosByIds(clubIds);

        // 获取当前用户 ID
        Long currentUserId = SecurityUtils.getCurrentUserId();
        String cacheLikeKey;
        String cacheCollectKey;
        // 查询用户点赞和收藏的缓存信息
        if (currentUserId != null){
            cacheLikeKey = CacheKeyUtil.buildCacheKey(CacheKey.USER_LIKED_POSTS, currentUserId);
            cacheCollectKey = CacheKeyUtil.buildCacheKey(CacheKey.USER_COLLECTED_POSTS, currentUserId);
        } else {
            cacheCollectKey = null;
            cacheLikeKey = null;
        }
        // 转换为 PostDetailVo
        return posts.stream()
                .map(post -> {
                    UserBriefDto user = userMap.get(post.getUserId());
                    ClubBriefDto club = clubMap.get(post.getClubId());
                    // 查询用户点赞和收藏的缓存信息
                    boolean isLiked = getStatus(currentUserId,cacheLikeKey, post.getPostId());
                    boolean isCollected = getStatus(currentUserId,cacheCollectKey, post.getPostId());
                    // 构建返回的帖子详情VO
                    return PostDetailVo.builder()
                            .postId(post.getPostId())
                            .userId(post.getUserId())
                            .username(user != null ? user.getName() : null)
                            .clubId(post.getClubId())
                            .clubName(club != null ? club.getName() : null)
                            .avatar(user != null ? user.getAvatar() : null)
                            .title(post.getTitle())
                            .content(post.getContent())
                            .likeCount(post.getLikeCount())
                            .likeStatus(isLiked)
                            .collectCount(post.getCollectCount())
                            .collectStatus(isCollected)
                            .commentCount(post.getCommentCount())
                            .viewCount(post.getViewCount())
                            .createdTime(post.getCreatedTime())
                            .updatedTime(post.getUpdatedTime())
                            .build();
                })
                .toList();
    }

    /**
     * 获取状态(点赞、收藏)
     */
    private boolean getStatus(Long currentUserId, String cacheKey, Long postId) {
        // 如果当前用户 ID 为空 (未登录)，则返回 false
        if (currentUserId == null) {
            return false;
        }
        // 1. 先尝试直接判断成员（命中则直接返回）
        Boolean isMember = redisUtil.isMember(cacheKey, postId);
        if (Boolean.TRUE.equals(isMember)) {
            return true;
        }
        // 2. 检查 key 是否存在，存在说明确实不是成员
        if (Boolean.TRUE.equals(redisUtil.hasKey(cacheKey))) {
            return false;
        }
        // 3. 加载缓存
        loadCache();
        // 4. 再次判断成员
        return Boolean.TRUE.equals(redisUtil.isMember(cacheKey, postId));
    }

    /**
     * 加载缓存（用户点赞和收藏的帖子）
     */
    public void loadCache() {
        Long currentUserId = SecurityUtils.getCurrentUserId();
        userFeignClient.loadCacheLikeAndCollect(currentUserId);
    }

    // ==================== 草稿 / 审核查询（同一 Post 聚合） ====================

    /**
     * 获取当前用户正在编辑的草稿。合并后草稿就是 post 表中 status=DRAFT 的那一行。
     */
    @Override
    public DraftVo getDraftDetail(Long userId) {
        Post post = postMapper.selectOne(new LambdaQueryWrapper<Post>()
                .eq(Post::getUserId, userId)
                .eq(Post::getStatus, PostStatus.DRAFT));
        if (post == null) {
            return null;
        }
        return toDraftVo(post, loadResources(post.getPostId()));
    }

    /**
     * 拉取一条待审核的内容。
     * <p>
     * 只用 Redisson 锁实现抢占式领取：按更新时间升序扫描待审核行，逐条尝试加锁；
     * 锁本身即代表“已被某个审核员领取”，持有 30 分钟后自动释放。
     */
    @Override
    public DraftVo claimPendingDraft(Long reviewerId) {
        List<Post> pending = postMapper.selectList(new LambdaQueryWrapper<Post>()
                .eq(Post::getStatus, PostStatus.PENDING)
                .orderByAsc(Post::getUpdatedTime));
        for (Post post : pending) {
            RLock claimLock = getClaimLock(post.getPostId());
            try {
                // 不等待、持有 30 分钟：拿不到说明已被其他审核员领走，继续看下一条
                if (!claimLock.tryLock(0, CLAIM_LEASE_MINUTES, TimeUnit.MINUTES)) {
                    continue;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException(PostApiStatus.SYSTEM_ERROR);
            }
            log.info("审核员 {} 拉取待审核内容成功: postId={}", reviewerId, post.getPostId());
            return toDraftVo(post, loadResources(post.getPostId()));
        }
        // 没有可领取的待审核内容
        log.info("审核员 {} 尝试拉取待审核内容，但当前无可用内容", reviewerId);
        throw new BusinessException(DraftApiStatus.NO_PENDING_DRAFT);
    }

    private RLock getClaimLock(Long postId) {
        return redissonClient.getLock(CacheKeyUtil.buildLockKey(CLAIM_LOCK_PREFIX + postId));
    }

    private List<String> loadResources(Long postId) {
        return postResourceMapper.selectByPostIds(List.of(postId)).stream()
                .map(PostResource::getResourcePath)
                .toList();
    }

    /**
     * 转草稿接口的响应对象：字段名保留 draftId/publishedPostId 以兼容既有前端契约，
     * 值都来自同一个统一内容 ID。
     */
    private DraftVo toDraftVo(Post post, List<String> resources) {
        return DraftVo.builder()
                .draftId(post.getPostId())
                .userId(post.getUserId())
                .clubId(post.getClubId())
                .title(post.getTitle())
                .content(post.getContent())
                .status(post.getStatus())
                .reviewRemark(post.getReviewRemark())
                .publishedPostId(post.getPublishedTime() == null ? null : post.getPostId())
                .resources(resources)
                .createdTime(post.getCreatedTime())
                .updatedTime(post.getUpdatedTime())
                .build();
    }
}
