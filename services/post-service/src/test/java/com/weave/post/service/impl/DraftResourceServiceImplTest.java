package com.weave.post.service.impl;

import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.model.model.dto.file.UploadPurpose;
import com.weave.post.config.DirectUploadProperties;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.mapper.FileObjectRecordMapper;
import com.weave.post.model.entity.FileObjectRecord;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.FileObjectInfo;
import com.weave.post.service.DraftResourceService;
import com.weave.post.service.DraftUploadPolicy;
import io.minio.StatObjectResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 确认链路测试：tmp/ → 转正 → 校验 → 登记；以及各类拒绝路径。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DraftResourceServiceImpl 草稿资源确认")
class DraftResourceServiceImplTest {

    private static final Long USER_ID = 7L;
    private static final String TMP = "tmp/res/7/202612/a.jpg";
    private static final String FINAL = "res/7/202612/a.jpg";

    @Mock
    private MinioUtil minioUtil;
    @Mock
    private FileObjectRecordMapper objectRecordMapper;
    @Mock
    private UploadFeignClient uploadFeignClient;

    private DraftResourceServiceImpl service;

    @BeforeEach
    void setUp() {
        DirectUploadProperties properties = new DirectUploadProperties();
        service = new DraftResourceServiceImpl(minioUtil, properties, objectRecordMapper,
                new DraftUploadPolicy(properties), uploadFeignClient);
    }

    private StatObjectResponse stat(String contentType, long size) {
        StatObjectResponse response = mock(StatObjectResponse.class);
        org.mockito.Mockito.lenient().when(response.contentType()).thenReturn(contentType);
        org.mockito.Mockito.lenient().when(response.size()).thenReturn(size);
        return response;
    }

    @Test
    @DisplayName("tmp/ Key 会转正为正式 Key，并按正式 Key 登记 PENDING")
    void resolvePromotesTmpKey() {
        when(uploadFeignClient.promote(any(FilePromoteRequest.class)))
                .thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));
        StatObjectResponse promoted = stat("image/jpeg", 1024L);
        when(minioUtil.statObject(FINAL)).thenReturn(promoted);

        DraftResourceService.ResolvedResources resolved = service.resolve(USER_ID, List.of(TMP));

        assertEquals(List.of(FINAL), resolved.objectNames());
        assertEquals(1024L, resolved.infos().get(FINAL).size());
        verify(objectRecordMapper).insertPendingIfAbsent(USER_ID, "DRAFT", FINAL, 1024L, "image/jpeg");

        ArgumentCaptor<FilePromoteRequest> captor = ArgumentCaptor.forClass(FilePromoteRequest.class);
        verify(uploadFeignClient).promote(captor.capture());
        assertEquals(UploadPurpose.DRAFT, captor.getValue().purpose());
        assertEquals(List.of(TMP), captor.getValue().objectNames());
    }

    @Test
    @DisplayName("已经是正式 Key 的资源不转正、不重复登记（保留 REFERENCED 语义）")
    void resolveKeepsFinalKeyUntouched() {
        StatObjectResponse existing = stat("image/png", 10L);
        when(minioUtil.statObject(FINAL)).thenReturn(existing);

        DraftResourceService.ResolvedResources resolved = service.resolve(USER_ID, List.of(FINAL));

        assertEquals(List.of(FINAL), resolved.objectNames());
        verifyNoInteractions(uploadFeignClient);
        verify(objectRecordMapper, never()).insertPendingIfAbsent(anyLong(), anyString(), anyString(), any(), anyString());
    }

    @Test
    @DisplayName("混合输入：tmp 与正式 Key 都保留原有顺序")
    void resolveKeepsOrderForMixedInput() {
        String final2 = "res/7/202612/b.png";
        when(uploadFeignClient.promote(any())).thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));
        StatObjectResponse first = stat("image/jpeg", 1L);
        StatObjectResponse second = stat("image/png", 2L);
        when(minioUtil.statObject(FINAL)).thenReturn(first);
        when(minioUtil.statObject(final2)).thenReturn(second);

        DraftResourceService.ResolvedResources resolved = service.resolve(USER_ID, List.of(final2, TMP));

        assertEquals(List.of(final2, FINAL), resolved.objectNames());
    }

    @Test
    @DisplayName("别人的 tmp/ Key 直接拒绝，不发起转正")
    void resolveRejectsOtherUsersTmpKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of("tmp/res/8/202612/a.jpg")));

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("非受管前缀（如绝对路径、外部 URL）拒绝")
    void resolveRejectsUnmanagedKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of("/etc/passwd")));

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("转正失败（临时对象不存在）映射为 FILE_NOT_FOUND，不写登记")
    void resolveMapsPromoteFailure() {
        when(uploadFeignClient.promote(any()))
                .thenReturn(List.of(FilePromoteItem.failure(TMP, 404, "文件不存在或尚未上传完成")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of(TMP)));

        assertEquals(DraftApiStatus.FILE_NOT_FOUND, ex.getStatus());
        verify(objectRecordMapper, never()).insertPendingIfAbsent(anyLong(), anyString(), anyString(), any(), anyString());
    }

    @Test
    @DisplayName("转正后 stat 不到对象：FILE_NOT_FOUND")
    void resolveFailsWhenObjectMissingAfterPromote() {
        when(uploadFeignClient.promote(any())).thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));
        when(minioUtil.statObject(FINAL)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of(TMP)));

        assertEquals(DraftApiStatus.FILE_NOT_FOUND, ex.getStatus());
    }

    @Test
    @DisplayName("类型/大小不合规：删除对象与登记并抛错")
    void resolveDeletesInvalidObject() {
        StatObjectResponse tooLarge = stat("video/mp4", 300L * 1024 * 1024);
        when(minioUtil.statObject(FINAL)).thenReturn(tooLarge);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of(FINAL)));

        assertEquals(DraftApiStatus.FILE_TOO_LARGE, ex.getStatus());
        verify(minioUtil).deleteFile(FINAL);
        verify(objectRecordMapper).deleteByObjectKey(FINAL, USER_ID);
    }

    @Test
    @DisplayName("markReferenced 只标记本批校验通过的 Key")
    void markReferencedOnlyKnownKeys() {
        Map<String, FileObjectInfo> infos = Map.of(FINAL, new FileObjectInfo(FINAL, 1L, "image/jpeg"));

        service.markReferenced(USER_ID, List.of(FINAL, "res/7/202612/unknown.jpg"), infos);

        verify(objectRecordMapper).markReferenced(FINAL, USER_ID);
        verify(objectRecordMapper, never()).markReferenced(eq("res/7/202612/unknown.jpg"), anyLong());
    }

    @Test
    @DisplayName("markUnreferenced 忽略非受管 Key 与别人的 Key")
    void markUnreferencedSkipsForeignKeys() {
        service.markUnreferenced(USER_ID, List.of("/etc/passwd", "res/8/202612/a.jpg", FINAL));

        verify(objectRecordMapper).markUnreferenced(FINAL, USER_ID);
        verify(objectRecordMapper, never()).markUnreferenced(eq("/etc/passwd"), anyLong());
        verify(objectRecordMapper, never()).markUnreferenced(eq("res/8/202612/a.jpg"), anyLong());
    }

    @Test
    @DisplayName("清理：删除超过保留期的 PENDING 对象与记录")
    void cleanupDeletesExpiredPendingObjects() {
        FileObjectRecord row = FileObjectRecord.builder()
                .id(1L).userId(USER_ID).purpose("DRAFT").objectKey(FINAL).status("PENDING")
                .createdTime(LocalDateTime.now().minusDays(30)).build();
        when(objectRecordMapper.selectExpiredPending(any(), eq(200)))
                .thenReturn(List.of(row))
                .thenReturn(List.of());
        when(minioUtil.deleteFile(FINAL)).thenReturn(true);

        int cleaned = service.cleanupExpired();

        assertEquals(1, cleaned);
        verify(minioUtil).deleteFile(FINAL);
        verify(objectRecordMapper).deleteById(1L);
        assertTrue(true);
    }
}
