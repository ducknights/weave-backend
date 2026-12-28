package com.weave.post.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.weave.model.constant.NotificationType;
import com.weave.model.model.dto.NotificationMessageDto;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.util.AfterCommit;
import com.weave.model.util.CacheKeyUtil;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.mapper.PostMapper;
import com.weave.post.mapper.PostResourceMapper;
import com.weave.post.model.dto.DraftDto;
import com.weave.post.model.entity.Post;
import com.weave.post.model.entity.PostResource;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.enums.PostStateEvent;
import com.weave.post.model.enums.PostStatus;
import com.weave.post.service.DraftCommandService;
import com.weave.post.service.PostChangePublisher;
import com.weave.post.service.PostStateMachineService;
import com.weave.rabbitmq.util.MQUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 草稿与审核命令实现。
 */
@Log4j2
@Service
@RequiredArgsConstructor
public class DraftCommandServiceImpl implements DraftCommandService {

    /** 草稿领取锁的前缀：锁存在即表示该内容已被审核员领取 */
    private static final String CLAIM_LOCK_PREFIX = "draft:claim:";

    /**
     * 占用“每个用户只能有一篇草稿”名额的状态。
     * 注意不能用 status != ARCHIVED：同一张表里还有 PUBLIC/HIDDEN/DELETED 的已发布内容。
     */
    private static final Set<PostStatus> ACTIVE_DRAFT_STATUSES =
            EnumSet.of(PostStatus.DRAFT, PostStatus.PENDING, PostStatus.REJECTED);

    /** 允许通过草稿接口编辑的状态 */
    private static final Set<PostStatus> EDITABLE_DRAFT_STATUSES =
            EnumSet.of(PostStatus.DRAFT, PostStatus.REJECTED);

    /** 允许物理删除（从未发布过）的状态 */
    private static final Set<PostStatus> DELETABLE_DRAFT_STATUSES =
            EnumSet.of(PostStatus.DRAFT, PostStatus.PENDING, PostStatus.REJECTED);

    private final PostMapper postMapper;
    private final PostResourceMapper postResourceMapper;
    private final UploadFeignClient uploadFeignClient;
    private final PostStateMachineService stateMachineService;
    private final PostChangePublisher publisher;
    private final MQUtil mqUtil;
    private final RedissonClient redissonClient;

    /**
     * 解析文件路径，将临时路径转为正式路径。
     */
    @Override
    public List<String> resolve(Long userId, List<String> objectNames) {
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }
        if (CollectionUtils.isEmpty(objectNames)) {
            return List.of();
        }
        List<String> keys = objectNames.stream()
                .filter(StringUtils::hasText)
                .toList();
        if (keys.isEmpty()) {
            return List.of();
        }
        Map<String, String> promoted = promote(userId, keys);
        List<String> result = new ArrayList<>(keys.size());
        for (String key : keys) {
            String finalKey = promoted.get(key);
            result.add(finalKey != null ? finalKey : key);
        }
        return result;
    }

    /**
     * 调 file-service 转正；任何一项失败都让本次保存失败（宁可让用户重传，也不写半个引用）。
     */
    private Map<String, String> promote(Long userId, List<String> keys) {
        List<FilePromoteItem> items;
        try {
            items = uploadFeignClient.promote(keys);
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("调用 file-service 转正失败: userId={}, keys={}", userId, keys, e);
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }
        if (items == null || items.size() != keys.size()) {
            log.error("file-service 转正返回数量不匹配: 期望={}, 实际={}", keys.size(), items == null ? 0 : items.size());
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }
        Map<String, String> mapping = new LinkedHashMap<>(items.size());
        for (FilePromoteItem item : items) {
            if (item == null || !item.succeeded()) {
                log.warn("转正失败: result={}", item);
                throw mapPromoteFailure(item);
            }
            mapping.put(item.tmpObjectName(), item.finalObjectName());
        }
        return mapping;
    }

    /**
     * 把 file-service 的失败码映射成草稿侧错误码（对前端语义保持一致）
     */
    private BusinessException mapPromoteFailure(FilePromoteItem item) {
        Integer code = item == null ? null : item.code();
        if (code == null) {
            return new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }
        return switch (code) {
            case 400 -> new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
            case 403 -> new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
            case 404 -> new BusinessException(DraftApiStatus.FILE_NOT_FOUND);
            default -> new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        };
    }

    // ==================== 草稿命令（本地事务） ====================

    @Override
    @Transactional
    public Long saveDraft(Long userId, DraftDto draftDto) {
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }
        // 只数未发布的草稿态；已发布内容也在这张表里，不能用 "status != 已归档" 的方式数
        Long activeCount = postMapper.selectCount(new LambdaQueryWrapper<Post>()
                .eq(Post::getUserId, userId)
                .in(Post::getStatus, ACTIVE_DRAFT_STATUSES));
        if (activeCount != null && activeCount >= 1) {
            throw new BusinessException(DraftApiStatus.DRAFT_ALREADY_EXISTS);
        }

        // 资源已在事务外转正为正式 Key；这里只负责落库
        List<String> resources = normalizeResources(draftDto.getResPath());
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
            saveResources(post.getPostId(), resources);
        }
        return post.getPostId();
    }

    @Override
    @Transactional
    public void updateDraft(Long draftId, Long userId, DraftDto draftDto) {
        Post post = requireOwnedDraft(draftId, userId);
        if (!EDITABLE_DRAFT_STATUSES.contains(post.getStatus())) {
            throw new BusinessException(DraftApiStatus.PERMISSION_DENIED);
        }
        List<String> resources = normalizeResources(draftDto.getResPath());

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
        replaceResources(draftId, resources);
    }

    @Override
    @Transactional
    public void deleteDraft(Long draftId, Long userId) {
        Post post = requireOwnedDraft(draftId, userId);
        if (!DELETABLE_DRAFT_STATUSES.contains(post.getStatus())) {
            // 已发布/已删除的内容不能经草稿接口删除，必须走 DELETE /api/post/{id}
            throw new BusinessException(DraftApiStatus.PERMISSION_DENIED);
        }
        deleteResources(draftId);
        postMapper.deleteById(draftId);
    }

    @Override
    @Transactional
    public void submitForReview(Long draftId, Long userId) {
        Post post = requireOwnedDraft(draftId, userId);
        PostStatus newStatus = stateMachineService.sendEvent(post, PostStateEvent.SUBMIT);
        post.setStatus(newStatus);
        postMapper.updateById(post);
    }

    /**
     * 审核通过并发布：同一行 PENDING → PUBLIC，回写审核信息与发布时间。
     */
    @Override
    @Transactional
    public void approve(Long draftId, Long reviewerId, String remark) {
        Post post = requirePost(draftId);
        PostStatus approved = stateMachineService.sendEvent(post, PostStateEvent.APPROVE);
        post.setStatus(approved);
        post.setReviewerId(reviewerId);
        post.setReviewRemark(remark);
        post.setPublishedTime(LocalDateTime.now());
        postMapper.updateById(post);

        // 新内容变为可见：登记 Bloom、发 ES 同步、清详情缓存（都在事务提交后生效）
        publisher.published(post);
        // 释放领取锁，避免草稿重回待审核时被这条残留的锁挡住（锁可能由其他线程持有，需强制释放）
        getClaimLock(draftId).forceUnlock();
        sendAuditNotification(post,
                "你的投稿《" + safeTitle(post) + "》已通过审核并发布",
                "{\"draftId\":" + draftId + ",\"postId\":" + post.getPostId() + "}");
        log.info("内容审核通过并已发布: postId={}, userId={}", draftId, post.getUserId());
    }

    @Override
    @Transactional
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

    // ==================== 私有 ====================

    /**
     * 发送审核结果通知（事务提交后）。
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

    private RLock getClaimLock(Long draftId) {
        return redissonClient.getLock(CacheKeyUtil.buildLockKey(CLAIM_LOCK_PREFIX + draftId));
    }

    private Post requirePost(Long draftId) {
        Post post = postMapper.selectById(draftId);
        if (post == null) {
            throw new BusinessException(DraftApiStatus.DRAFT_NOT_FOUND);
        }
        return post;
    }

    private Post requireOwnedDraft(Long draftId, Long userId) {
        Post post = requirePost(draftId);
        if (!post.getUserId().equals(userId)) {
            throw new BusinessException(DraftApiStatus.PERMISSION_DENIED);
        }
        return post;
    }

    private void saveResources(Long postId, List<String> resourcePaths) {
        for (String path : resourcePaths) {
            postResourceMapper.insert(PostResource.builder()
                    .postId(postId)
                    .resourcePath(path)
                    .build());
        }
    }

    private void replaceResources(Long postId, List<String> resources) {
        deleteResources(postId);
        saveResources(postId, resources);
    }

    private void deleteResources(Long postId) {
        postResourceMapper.delete(new LambdaQueryWrapper<PostResource>()
                .eq(PostResource::getPostId, postId));
    }

    private List<String> normalizeResources(List<String> resources) {
        if (CollectionUtils.isEmpty(resources)) {
            return List.of();
        }
        return resources.stream()
                .filter(StringUtils::hasText)
                .toList();
    }
}
