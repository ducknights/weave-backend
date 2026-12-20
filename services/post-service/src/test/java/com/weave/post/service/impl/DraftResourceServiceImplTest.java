package com.weave.post.service.impl;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.model.enums.DraftApiStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 草稿资源确认：tmp/ → 正式 Key。业务服务不再做类型/大小校验，只负责转正与归属。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DraftResourceServiceImpl 转正")
class DraftResourceServiceImplTest {

    private static final Long USER_ID = 7L;
    private static final String TMP = "tmp/7/a.jpg";
    private static final String FINAL = "7/a.jpg";

    @Mock
    private UploadFeignClient uploadFeignClient;

    @InjectMocks
    private DraftResourceServiceImpl service;

    @Test
    @DisplayName("tmp/ Key 转正为正式 Key，顺序保持不变")
    void resolvePromotesTmpKey() {
        when(uploadFeignClient.promote(any(FilePromoteRequest.class)))
                .thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));

        List<String> resolved = service.resolve(USER_ID, List.of(TMP));

        assertEquals(List.of(FINAL), resolved);
        ArgumentCaptor<FilePromoteRequest> captor = ArgumentCaptor.forClass(FilePromoteRequest.class);
        verify(uploadFeignClient).promote(captor.capture());
        assertEquals(USER_ID, captor.getValue().userId());
        assertEquals(List.of(TMP), captor.getValue().objectNames());
    }

    @Test
    @DisplayName("已经是正式 Key：不转正，原样返回（编辑时前端可能回传上次的 Key）")
    void resolveKeepsFinalKey() {
        assertEquals(List.of(FINAL), service.resolve(USER_ID, List.of(FINAL)));
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("混合输入：tmp 转正、正式 Key 保留，顺序不变")
    void resolveKeepsOrderForMixedInput() {
        String final2 = "7/b.png";
        when(uploadFeignClient.promote(any())).thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));

        assertEquals(List.of(final2, FINAL), service.resolve(USER_ID, List.of(final2, TMP)));
    }

    @Test
    @DisplayName("空资源：不调用转正")
    void resolveEmpty() {
        assertEquals(List.of(), service.resolve(USER_ID, List.of()));
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("别人的 tmp/ Key 拒绝，不发起转正")
    void resolveRejectsOtherUsersTmpKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of("tmp/8/a.jpg")));

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
        verify(uploadFeignClient, never()).promote(any());
    }

    @Test
    @DisplayName("别人的正式 Key 拒绝")
    void resolveRejectsOtherUsersFinalKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of("8/a.jpg")));

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
    }

    @Test
    @DisplayName("转正失败（临时对象不存在）映射为 FILE_NOT_FOUND")
    void resolveMapsPromoteFailure() {
        when(uploadFeignClient.promote(any()))
                .thenReturn(List.of(FilePromoteItem.failure(TMP, 404, "文件不存在")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of(TMP)));

        assertEquals(DraftApiStatus.FILE_NOT_FOUND, ex.getStatus());
    }

    @Test
    @DisplayName("file-service 不可用 → UPLOAD_SERVICE_UNAVAILABLE")
    void resolveMapsServiceFailure() {
        when(uploadFeignClient.promote(any())).thenThrow(new RuntimeException("timeout"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolve(USER_ID, List.of(TMP)));

        assertEquals(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE, ex.getStatus());
    }
}