package com.weave.post.service.impl;

import com.weave.model.model.dto.file.FilePromoteItem;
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
import com.weave.post.service.PostChangePublisher;
import com.weave.post.service.PostStateMachineService;
import com.weave.rabbitmq.util.MQUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 草稿命令：转正、保存/更新/删除、提交、审核通过/驳回。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DraftCommandServiceImpl 草稿与审核")
class DraftCommandServiceImplTest {

    private static final Long ID = 1001L;
    private static final Long AUTHOR_ID = 7L;
    private static final String TMP = "tmp/7/a.jpg";
    private static final String FINAL = "7/a.jpg";

    @Mock
    private PostMapper postMapper;
    @Mock
    private PostResourceMapper postResourceMapper;
    @Mock
    private UploadFeignClient uploadFeignClient;
    @Mock
    private PostStateMachineService stateMachineService;
    @Mock
    private PostChangePublisher publisher;
    @Mock
    private MQUtil mqUtil;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RLock claimLock;

    @InjectMocks
    private DraftCommandServiceImpl draftCommandService;

    private DraftDto dto(List<String> resources) {
        DraftDto dto = new DraftDto();
        dto.setTitle("草稿标题");
        dto.setContent("草稿正文");
        dto.setClubId(10L);
        dto.setResPath(resources);
        return dto;
    }

    private Post post(PostStatus status) {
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

    // ========================= resolve（转正） =========================

    @Test
    @DisplayName("tmp/ Key 转正为正式 Key，顺序保持不变")
    void resolvePromotesTmpKey() {
        when(uploadFeignClient.promote(anyList()))
                .thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));

        assertEquals(List.of(FINAL), draftCommandService.resolve(AUTHOR_ID, List.of(TMP)));

        ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
        verify(uploadFeignClient).promote(captor.capture());
        assertEquals(List.of(TMP), captor.getValue());
    }

    @Test
    @DisplayName("已是正式 Key：由 file-service 幂等确认后原样返回（编辑时前端可能回传上次的 Key）")
    void resolveKeepsFinalKey() {
        when(uploadFeignClient.promote(any())).thenReturn(List.of(FilePromoteItem.success(FINAL, FINAL)));

        assertEquals(List.of(FINAL), draftCommandService.resolve(AUTHOR_ID, List.of(FINAL)));
    }

    @Test
    @DisplayName("混合输入：tmp 转正、正式 Key 保留，顺序不变")
    void resolveKeepsOrderForMixedInput() {
        String final2 = "7/b.png";
        when(uploadFeignClient.promote(any())).thenReturn(List.of(
                FilePromoteItem.success(final2, final2),
                FilePromoteItem.success(TMP, FINAL)));

        assertEquals(List.of(final2, FINAL), draftCommandService.resolve(AUTHOR_ID, List.of(final2, TMP)));
    }

    @Test
    @DisplayName("空资源：不调用转正")
    void resolveEmpty() {
        assertEquals(List.of(), draftCommandService.resolve(AUTHOR_ID, List.of()));
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("别人的 tmp/ 或正式 Key：file-service 判 403，映射为 FILE_ACCESS_DENIED")
    void resolveRejectsOtherUsersKey() {
        when(uploadFeignClient.promote(any())).thenAnswer(invocation -> {
            List<String> keys = invocation.getArgument(0);
            return keys.stream().map(key -> FilePromoteItem.failure(key, 403)).toList();
        });

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.resolve(AUTHOR_ID, List.of("tmp/8/a.jpg"))).getStatus());
        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.resolve(AUTHOR_ID, List.of("8/a.jpg"))).getStatus());
    }

    @Test
    @DisplayName("转正失败（临时对象不存在）映射为 FILE_NOT_FOUND")
    void resolveMapsPromoteFailure() {
        when(uploadFeignClient.promote(any()))
                .thenReturn(List.of(FilePromoteItem.failure(TMP, 404)));

        assertEquals(DraftApiStatus.FILE_NOT_FOUND,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.resolve(AUTHOR_ID, List.of(TMP))).getStatus());
    }

    @Test
    @DisplayName("file-service 不可用 → UPLOAD_SERVICE_UNAVAILABLE")
    void resolveMapsServiceFailure() {
        when(uploadFeignClient.promote(any())).thenThrow(new RuntimeException("timeout"));

        assertEquals(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.resolve(AUTHOR_ID, List.of(TMP))).getStatus());
    }

    // ========================= saveDraft =========================

    @Test
    @DisplayName("保存草稿：插入 post 行、status=DRAFT、计数清零，返回的 id 即内容 id")
    void saveDraftInsertsPostRow() {
        when(postMapper.selectCount(any())).thenReturn(0L);
        when(postMapper.insert(any(Post.class))).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setPostId(ID);
            return 1;
        });

        assertEquals(ID, draftCommandService.saveDraft(AUTHOR_ID, dto(List.of())));

        ArgumentCaptor<Post> captor = ArgumentCaptor.forClass(Post.class);
        verify(postMapper).insert(captor.capture());
        Post saved = captor.getValue();
        assertEquals(AUTHOR_ID, saved.getUserId());
        assertEquals(PostStatus.DRAFT, saved.getStatus());
        assertEquals(0, saved.getViewCount());
        verifyNoInteractions(postResourceMapper);
    }

    @Test
    @DisplayName("每个用户只能有一篇未发布草稿：已有草稿时拒绝")
    void saveDraftRejectsWhenActiveDraftExists() {
        when(postMapper.selectCount(any())).thenReturn(1L);

        assertEquals(DraftApiStatus.DRAFT_ALREADY_EXISTS,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.saveDraft(AUTHOR_ID, dto(List.of()))).getStatus());
        verify(postMapper, never()).insert(any(Post.class));
    }

    @Test
    @DisplayName("保存草稿带资源：资源写入 post_resource")
    void saveDraftWritesResources() {
        when(postMapper.selectCount(any())).thenReturn(0L);
        when(postMapper.insert(any(Post.class))).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setPostId(ID);
            return 1;
        });

        draftCommandService.saveDraft(AUTHOR_ID, dto(List.of(FINAL)));

        ArgumentCaptor<PostResource> captor = ArgumentCaptor.forClass(PostResource.class);
        verify(postResourceMapper).insert(captor.capture());
        assertEquals(ID, captor.getValue().getPostId());
        assertEquals(FINAL, captor.getValue().getResourcePath());
    }

    // ========================= updateDraft =========================

    @Test
    @DisplayName("REJECTED 编辑：经 REVISE 回 DRAFT、清空驳回备注、覆盖资源")
    void updateDraftRevisesRejected() {
        Post post = post(PostStatus.REJECTED);
        post.setReviewRemark("图片不清晰");
        when(postMapper.selectById(ID)).thenReturn(post);
        when(stateMachineService.sendEvent(post, PostStateEvent.REVISE)).thenReturn(PostStatus.DRAFT);

        draftCommandService.updateDraft(ID, AUTHOR_ID, dto(List.of()));

        verify(stateMachineService).sendEvent(post, PostStateEvent.REVISE);
        assertEquals(PostStatus.DRAFT, post.getStatus());
        assertNull(post.getReviewRemark());
        verify(postMapper).updateById(post);
        verify(postResourceMapper).delete(any());
    }

    @Test
    @DisplayName("PENDING / PUBLIC 不可经草稿接口编辑")
    void updateDraftRejectsNonEditableStatus() {
        when(postMapper.selectById(ID)).thenReturn(post(PostStatus.PENDING));
        assertEquals(DraftApiStatus.PERMISSION_DENIED,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.updateDraft(ID, AUTHOR_ID, dto(List.of()))).getStatus());

        reset(postMapper);
        when(postMapper.selectById(ID)).thenReturn(post(PostStatus.PUBLIC));
        assertEquals(DraftApiStatus.PERMISSION_DENIED,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.updateDraft(ID, AUTHOR_ID, dto(List.of()))).getStatus());
        verifyNoInteractions(stateMachineService);
    }

    // ========================= deleteDraft =========================

    @Test
    @DisplayName("删除草稿：删资源行与内容行")
    void deleteDraftDeletesRows() {
        when(postMapper.selectById(ID)).thenReturn(post(PostStatus.DRAFT));

        draftCommandService.deleteDraft(ID, AUTHOR_ID);

        verify(postResourceMapper).delete(any());
        verify(postMapper).deleteById(ID);
    }

    @Test
    @DisplayName("已发布帖子不能经 deleteDraft 物理删除")
    void deleteDraftRejectsPublished() {
        when(postMapper.selectById(ID)).thenReturn(post(PostStatus.PUBLIC));

        assertEquals(DraftApiStatus.PERMISSION_DENIED,
                assertThrows(BusinessException.class,
                        () -> draftCommandService.deleteDraft(ID, AUTHOR_ID)).getStatus());
        verify(postMapper, never()).deleteById(anyLong());
    }

    // ========================= submit / approve / reject =========================

    @Test
    @DisplayName("提交审核：状态机 SUBMIT 返回 PENDING")
    void submitForReviewSendsSubmitEvent() {
        Post post = post(PostStatus.DRAFT);
        when(postMapper.selectById(ID)).thenReturn(post);
        when(stateMachineService.sendEvent(post, PostStateEvent.SUBMIT)).thenReturn(PostStatus.PENDING);

        draftCommandService.submitForReview(ID, AUTHOR_ID);

        assertEquals(PostStatus.PENDING, post.getStatus());
        verify(postMapper).updateById(post);
    }

    @Test
    @DisplayName("审核通过：同一行 PENDING→PUBLIC，不插新行；广播、解锁、通知")
    void approvePublishesSameRow() {
        Post post = post(PostStatus.PENDING);
        when(postMapper.selectById(ID)).thenReturn(post);
        when(stateMachineService.sendEvent(post, PostStateEvent.APPROVE)).thenReturn(PostStatus.PUBLIC);
        when(redissonClient.getLock(anyString())).thenReturn(claimLock);

        draftCommandService.approve(ID, 99L, "通过");

        assertEquals(PostStatus.PUBLIC, post.getStatus());
        assertEquals(99L, post.getReviewerId());
        assertEquals("通过", post.getReviewRemark());
        assertNotNull(post.getPublishedTime());
        verify(postMapper).updateById(post);
        verify(postMapper, never()).insert(any(Post.class));
        verify(publisher).published(post);
        verify(claimLock).forceUnlock();
        verify(mqUtil).sendNotification(any());
    }

    @Test
    @DisplayName("审核驳回：状态机 REJECT 后写 REJECTED 与审核信息")
    void rejectSetsRejected() {
        Post post = post(PostStatus.PENDING);
        when(postMapper.selectById(ID)).thenReturn(post);
        when(stateMachineService.sendEvent(post, PostStateEvent.REJECT)).thenReturn(PostStatus.REJECTED);
        when(redissonClient.getLock(anyString())).thenReturn(claimLock);

        draftCommandService.reject(ID, 99L, "不符合要求");

        assertEquals(PostStatus.REJECTED, post.getStatus());
        assertEquals("不符合要求", post.getReviewRemark());
        verify(postMapper).updateById(post);
        verify(claimLock).forceUnlock();
        verify(mqUtil).sendNotification(any());
        verify(publisher, never()).published(any());
    }

    @Test
    @DisplayName("保存/更新不触发发布广播（只有审核通过才广播）")
    void draftWritesDoNotBroadcast() {
        when(postMapper.selectCount(any())).thenReturn(0L);
        when(postMapper.insert(any(Post.class))).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setPostId(ID);
            return 1;
        });

        draftCommandService.saveDraft(AUTHOR_ID, dto(List.of()));

        verify(publisher, never()).published(any());
        verify(publisher, never()).syncSearchAfterCommit(anyString(), any());
    }
}
