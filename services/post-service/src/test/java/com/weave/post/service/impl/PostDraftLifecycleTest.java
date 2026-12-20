package com.weave.post.service.impl;

import com.weave.post.model.dto.DraftDto;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.FileObjectInfo;
import com.weave.post.service.DraftUploadService;
import com.weave.model.constant.PostOperation;
import com.weave.model.model.dto.PostSyncMessageDto;
import com.weave.model.util.CacheKeyUtil;
import com.weave.post.exception.BusinessException;
import com.weave.post.mapper.PostMapper;
import com.weave.post.mapper.PostResourceMapper;
import com.weave.post.model.constant.CacheSpec;
import com.weave.post.model.dto.PostDto;
import com.weave.post.model.entity.Post;
import com.weave.post.model.entity.PostResource;
import com.weave.post.model.enums.PostApiStatus;
import com.weave.post.model.enums.PostStateEvent;
import com.weave.post.model.enums.PostStatus;
import com.weave.post.service.PostStateMachineService;
import com.weave.rabbitmq.util.MQUtil;
import com.weave.redis.bloom.BloomResource;
import com.weave.redis.bloom.BloomService;
import com.weave.redis.constant.CacheKey;
import com.weave.redis.util.RedisUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 真合并后的草稿生命周期测试：草稿和已发布内容共用同一个 Post 聚合、同一个 ID、同一个状态机。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Post 统一聚合：草稿/审核/发布生命周期")
class PostDraftLifecycleTest {

    @Mock
    private PostMapper postMapper;
    @Mock
    private PostResourceMapper postResourceMapper;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private RedisUtil redisUtil;
    @Mock
    private MQUtil mqUtil;
    @Mock
    private PostStateMachineService stateMachineService;
    @Mock
    private BloomService bloomService;
    @Mock
    private DraftUploadService draftUploadService;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RLock claimLock;

    @InjectMocks
    private PostCommandServiceImpl postCommandService;

    private static final Long ID = 1001L;
    private static final Long AUTHOR_ID = 7L;

    private Post buildPost(PostStatus status) {
        return Post.builder()
                .postId(ID)
                .userId(AUTHOR_ID)
                .clubId(10L)
                .title("草稿标题")
                .content("草稿正文")
                .status(status)
                .viewCount(0)
                .likeCount(0)
                .collectCount(0)
                .commentCount(0)
                .build();
    }

    private DraftDto draftDto(List<String> resources) {
        DraftDto dto = new DraftDto();
        dto.setTitle("草稿标题");
        dto.setContent("草稿正文");
        dto.setClubId(10L);
        dto.setResPath(resources);
        return dto;
    }

    // ========================= saveDraft =========================

    @Test
    @DisplayName("保存草稿：直接插入 post 表、status=DRAFT、计数清零，返回的 id 即内容 id")
    void saveDraft_shouldInsertPostRowInDraftState() {
        when(postMapper.selectCount(any())).thenReturn(0L);
        when(draftUploadService.validateResources(AUTHOR_ID, List.of())).thenReturn(Map.of());
        when(postMapper.insert(any(Post.class))).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setPostId(ID);
            return 1;
        });

        Long id = postCommandService.saveDraft(AUTHOR_ID, draftDto(List.of()));

        assertEquals(ID, id);
        ArgumentCaptor<Post> captor = ArgumentCaptor.forClass(Post.class);
        verify(postMapper).insert(captor.capture());
        Post saved = captor.getValue();
        assertEquals(AUTHOR_ID, saved.getUserId());
        assertEquals(PostStatus.DRAFT, saved.getStatus());
        assertEquals(0, saved.getViewCount());
        assertEquals(0, saved.getLikeCount());
        verifyNoInteractions(postResourceMapper);
    }

    @Test
    @DisplayName("每个用户只能有一篇未发布草稿：已有草稿时拒绝，不校验资源、不插入")
    void saveDraft_shouldRejectWhenActiveDraftExists() {
        when(postMapper.selectCount(any())).thenReturn(1L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> postCommandService.saveDraft(AUTHOR_ID, draftDto(List.of())));

        assertEquals(DraftApiStatus.DRAFT_ALREADY_EXISTS, ex.getStatus());
        verify(postMapper, never()).insert(any(Post.class));
        verifyNoInteractions(draftUploadService);
    }

    @Test
    @DisplayName("保存草稿带资源：资源写入统一的 post_resource，并带文件元数据")
    void saveDraft_shouldSaveResourcesToUnifiedPostResourceTable() {
        String path = "res/7/202612/a.jpg";
        FileObjectInfo info = new FileObjectInfo(path, 123L, "image/jpeg");
        Map<String, FileObjectInfo> infos = Map.of(path, info);
        when(postMapper.selectCount(any())).thenReturn(0L);
        when(draftUploadService.validateResources(AUTHOR_ID, List.of(path))).thenReturn(infos);
        when(postMapper.insert(any(Post.class))).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setPostId(ID);
            return 1;
        });

        Long id = postCommandService.saveDraft(AUTHOR_ID, draftDto(List.of(path)));

        assertEquals(ID, id);
        ArgumentCaptor<PostResource> captor = ArgumentCaptor.forClass(PostResource.class);
        verify(postResourceMapper).insert(captor.capture());
        PostResource saved = captor.getValue();
        assertEquals(ID, saved.getPostId());
        assertEquals(path, saved.getResourcePath());
        assertEquals(123L, saved.getFileSize());
        assertEquals("image/jpeg", saved.getContentType());
        verify(draftUploadService).markReferenced(AUTHOR_ID, List.of(path), infos);
    }

    // ========================= updateDraft =========================

    @Test
    @DisplayName("REJECTED 编辑：经 REVISE 事件回到 DRAFT、清空驳回备注、覆盖资源")
    void updateDraft_rejectedShouldReviseAndReturnToDraft() {
        Post post = buildPost(PostStatus.REJECTED);
        post.setReviewRemark("图片不清晰");
        when(postMapper.selectById(ID)).thenReturn(post);
        when(postResourceMapper.selectByPostIds(List.of(ID))).thenReturn(List.of());
        when(draftUploadService.validateResources(AUTHOR_ID, List.of())).thenReturn(Map.of());
        when(stateMachineService.sendEvent(post, PostStateEvent.REVISE)).thenReturn(PostStatus.DRAFT);

        postCommandService.updateDraft(ID, AUTHOR_ID, draftDto(List.of()));

        verify(stateMachineService).sendEvent(post, PostStateEvent.REVISE);
        assertEquals(PostStatus.DRAFT, post.getStatus());
        assertNull(post.getReviewRemark());
        verify(postMapper).updateById(post);
        verify(postResourceMapper).delete(any());
    }

    @Test
    @DisplayName("PENDING 不可编辑：不触发状态机、不落库")
    void updateDraft_pendingShouldBeRejected() {
        when(postMapper.selectById(ID)).thenReturn(buildPost(PostStatus.PENDING));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> postCommandService.updateDraft(ID, AUTHOR_ID, draftDto(List.of())));

        assertEquals(DraftApiStatus.PERMISSION_DENIED, ex.getStatus());
        verifyNoInteractions(stateMachineService);
        verify(postMapper, never()).updateById(any(Post.class));
    }

    @Test
    @DisplayName("PUBLIC 已发布内容不能走草稿接口编辑")
    void updateDraft_publicShouldBeRejected() {
        when(postMapper.selectById(ID)).thenReturn(buildPost(PostStatus.PUBLIC));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> postCommandService.updateDraft(ID, AUTHOR_ID, draftDto(List.of())));

        assertEquals(DraftApiStatus.PERMISSION_DENIED, ex.getStatus());
        verify(postMapper, never()).updateById(any(Post.class));
    }

    // ========================= deleteDraft =========================

    @Test
    @DisplayName("删除草稿：资源退回待清理、删 post_resource、物理删 post 行")
    void deleteDraft_shouldDeleteResourcesAndPostRow() {
        String path = "res/7/202612/a.jpg";
        Post post = buildPost(PostStatus.DRAFT);
        when(postMapper.selectById(ID)).thenReturn(post);
        when(postResourceMapper.selectByPostIds(List.of(ID)))
                .thenReturn(List.of(PostResource.builder().postId(ID).resourcePath(path).build()));

        postCommandService.deleteDraft(ID, AUTHOR_ID);

        verify(draftUploadService).markUnreferenced(AUTHOR_ID, List.of(path));
        verify(postResourceMapper).delete(any());
        verify(postMapper).deleteById(ID);
    }

    @Test
    @DisplayName("已发布帖子不能经 deleteDraft 物理删除")
    void deleteDraft_shouldRejectPublishedPost() {
        when(postMapper.selectById(ID)).thenReturn(buildPost(PostStatus.PUBLIC));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> postCommandService.deleteDraft(ID, AUTHOR_ID));

        assertEquals(DraftApiStatus.PERMISSION_DENIED, ex.getStatus());
        verify(postMapper, never()).deleteById(anyLong());
        verifyNoInteractions(draftUploadService);
    }

    // ========================= submit / approve / reject =========================

    @Test
    @DisplayName("提交审核：由状态机 SUBMIT 返回 PENDING 并落库")
    void submitForReview_shouldSendSubmitEvent() {
        Post post = buildPost(PostStatus.DRAFT);
        when(postMapper.selectById(ID)).thenReturn(post);
        when(stateMachineService.sendEvent(post, PostStateEvent.SUBMIT)).thenReturn(PostStatus.PENDING);

        postCommandService.submitForReview(ID, AUTHOR_ID);

        assertEquals(PostStatus.PENDING, post.getStatus());
        verify(postMapper).updateById(post);
    }

    @Test
    @DisplayName("审核通过：同一行 PENDING→PUBLIC，不插入新 post，ID 不变；只发一次发布同步")
    void approve_shouldUpdateSameRowToPublic() {
        Post post = buildPost(PostStatus.PENDING);
        when(postMapper.selectById(ID)).thenReturn(post);
        when(stateMachineService.sendEvent(post, PostStateEvent.APPROVE)).thenReturn(PostStatus.PUBLIC);
        when(redissonClient.getLock(anyString())).thenReturn(claimLock);

        postCommandService.approve(ID, 99L, "通过");

        assertEquals(PostStatus.PUBLIC, post.getStatus());
        assertEquals(99L, post.getReviewerId());
        assertEquals("通过", post.getReviewRemark());
        assertNotNull(post.getPublishedTime(), "通过时必须写入发布时间");
        verify(postMapper).updateById(post);
        verify(postMapper, never()).insert(any(Post.class));
        verify(postMapper, never()).deleteById(anyLong());
        verify(bloomService).markCreated(BloomResource.POST, ID);
        verify(mqUtil).sendToES(argThat(msg -> msg instanceof PostSyncMessageDto sync
                && PostOperation.PUBLISH.equals(sync.getOperation())));
        verify(mqUtil).sendNotification(any());
        verify(claimLock).forceUnlock();
        // 同一 id 的详情缓存必须清掉：草稿阶段被查过可能已缓存空占位
        verify(redisUtil).delete(CacheKeyUtil.buildCacheKey(CacheSpec.PostHash.POST_DETAIL, ID));
        verify(redisUtil).delete(CacheKeyUtil.buildCacheKey(CacheKey.POST_HASH, ID));
    }

    @Test
    @DisplayName("审核驳回：状态机 REJECT 后写 REJECTED 与审核信息")
    void reject_shouldSetRejected() {
        Post post = buildPost(PostStatus.PENDING);
        when(postMapper.selectById(ID)).thenReturn(post);
        when(stateMachineService.sendEvent(post, PostStateEvent.REJECT)).thenReturn(PostStatus.REJECTED);
        when(redissonClient.getLock(anyString())).thenReturn(claimLock);

        postCommandService.reject(ID, 99L, "不符合要求");

        assertEquals(PostStatus.REJECTED, post.getStatus());
        assertEquals(99L, post.getReviewerId());
        assertEquals("不符合要求", post.getReviewRemark());
        verify(postMapper).updateById(post);
        verify(mqUtil).sendNotification(any());
        verify(claimLock).forceUnlock();
    }

    // ========================= 帖子接口的状态边界 =========================

    @Test
    @DisplayName("帖子接口不能修改草稿，返回 POST_NOT_FOUND")
    void updatePost_shouldRejectDraftStatus() {
        when(postMapper.selectById(ID)).thenReturn(buildPost(PostStatus.DRAFT));
        PostDto dto = new PostDto();
        dto.setTitle("x");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> postCommandService.updatePost(ID, AUTHOR_ID, dto));

        assertEquals(PostApiStatus.POST_NOT_FOUND, ex.getStatus());
        verify(postMapper, never()).updateById(any(Post.class));
    }

    @Test
    @DisplayName("已删除内容不能通过帖子接口编辑")
    void updatePost_shouldRejectDeletedStatus() {
        when(postMapper.selectById(ID)).thenReturn(buildPost(PostStatus.DELETED));
        PostDto dto = new PostDto();
        dto.setTitle("x");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> postCommandService.updatePost(ID, AUTHOR_ID, dto));

        assertEquals(PostApiStatus.DELETED_POST_CANNOT_EDIT, ex.getStatus());
        verify(postMapper, never()).updateById(any(Post.class));
    }
}
