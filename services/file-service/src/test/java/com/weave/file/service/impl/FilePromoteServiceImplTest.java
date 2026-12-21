package com.weave.file.service.impl;

import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import io.minio.StatObjectResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 转正语义测试：幂等、先 copy 后删、归属校验、临时对象缺失。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("FilePromoteServiceImpl 转正")
class FilePromoteServiceImplTest {

    private static final String TMP = "tmp/1001/abc.jpg";
    private static final String FINAL = "1001/abc.jpg";

    @Mock
    private MinioUtil minioUtil;

    private FilePromoteServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new FilePromoteServiceImpl(minioUtil);
    }

    private StatObjectResponse stat() {
        // 不要在 when(...).thenReturn(stat(...)) 里再嵌套 stubbing：Mockito 会报 UnfinishedStubbing
        return mock(StatObjectResponse.class);
    }

    @Test
    @DisplayName("正常转正：copy 到正式 Key 后删除临时对象，返回正式 Key")
    void promoteCopiesThenDeletesTmp() {
        when(minioUtil.statObject(FINAL)).thenReturn(null);
        when(minioUtil.statObject(TMP)).thenReturn(stat());

        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(1001L, List.of(TMP)));

        assertEquals(1, items.size());
        assertTrue(items.get(0).succeeded());
        assertEquals(FINAL, items.get(0).objectName());
        verify(minioUtil).copyObject(TMP, FINAL);
        verify(minioUtil).deleteFile(TMP);
    }

    @Test
    @DisplayName("幂等：正式对象已存在时视为成功，不再复制，并清掉残留的临时对象")
    void promoteIsIdempotentWhenFinalExists() {
        when(minioUtil.statObject(FINAL)).thenReturn(stat());

        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(1001L, List.of(TMP)));

        assertTrue(items.get(0).succeeded());
        assertEquals(FINAL, items.get(0).objectName());
        verify(minioUtil, never()).copyObject(anyString(), anyString());
        verify(minioUtil).deleteFile(TMP);
    }

    @Test
    @DisplayName("临时对象不存在（没传成功或已被生命周期清理）：返回失败项，不复制")
    void promoteFailsWhenTmpMissing() {
        when(minioUtil.statObject(FINAL)).thenReturn(null);
        when(minioUtil.statObject(TMP)).thenReturn(null);

        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(1001L, List.of(TMP)));

        assertFalse(items.get(0).succeeded());
        assertEquals(UploadApiStatus.FILE_NOT_FOUND.getMsg(), items.get(0).error());
        assertEquals(UploadApiStatus.FILE_NOT_FOUND.getCode(), items.get(0).code());
        verify(minioUtil, never()).copyObject(anyString(), anyString());
    }

    @Test
    @DisplayName("归属校验：别人的 tmp/ 对象不允许转正")
    void promoteRejectsOtherUsersObject() {
        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(2002L, List.of(TMP)));

        assertFalse(items.get(0).succeeded());
        assertEquals(UploadApiStatus.FILE_ACCESS_DENIED.getMsg(), items.get(0).error());
        assertEquals(UploadApiStatus.FILE_ACCESS_DENIED.getCode(), items.get(0).code());
        verifyNoInteractions(minioUtil);
    }

    @Test
    @DisplayName("头像与草稿共用一种 Key 布局：tmp/{userId}/... 可直接按头像用途转正")
    void promoteAvatarUsesSameLayout() {
        String avatarTmp = "tmp/1001/avatar.jpg";
        String avatarFinal = "1001/avatar.jpg";
        when(minioUtil.statObject(avatarFinal)).thenReturn(null);
        when(minioUtil.statObject(avatarTmp)).thenReturn(stat());

        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(1001L, List.of(avatarTmp)));

        assertTrue(items.get(0).succeeded());
        assertEquals(avatarFinal, items.get(0).objectName());
        verify(minioUtil).copyObject(avatarTmp, avatarFinal);
    }

    @Test
    @DisplayName("路径穿越被拒")
    void promoteRejectsPathTraversal() {
        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(1001L, List.of("tmp/1001/../1002/x.jpg")));

        assertFalse(items.get(0).succeeded());
        assertEquals(UploadApiStatus.FILE_PATH_INVALID.getMsg(), items.get(0).error());
        assertEquals(UploadApiStatus.FILE_PATH_INVALID.getCode(), items.get(0).code());
    }

    @Test
    @DisplayName("部分失败不影响同批其它项：逐项返回结果")
    void promoteReturnsPerItemResults() {
        String okTmp = "tmp/1001/ok.png";
        String missingTmp = "tmp/1001/missing.png";
        when(minioUtil.statObject("1001/ok.png")).thenReturn(null);
        when(minioUtil.statObject(okTmp)).thenReturn(stat());
        when(minioUtil.statObject("1001/missing.png")).thenReturn(null);
        when(minioUtil.statObject(missingTmp)).thenReturn(null);

        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(1001L, List.of(okTmp, missingTmp)));

        assertEquals(2, items.size());
        assertTrue(items.get(0).succeeded());
        assertFalse(items.get(1).succeeded());
        verify(minioUtil).copyObject(eq(okTmp), eq("1001/ok.png"));
    }

    @Test
    @DisplayName("未登录（userId 为空）直接拒绝")
    void promoteRequiresUser() {
        assertEquals(UploadApiStatus.UNAUTHORIZED,
                assertThrows(BusinessException.class,
                        () -> service.promote(new FilePromoteRequest(null, List.of(TMP))))
                        .getStatus());
    }

    @Test
    @DisplayName("多对象并发转正：返回顺序与请求顺序一致，单项失败不影响其它项")
    void promoteMultipleKeysKeepsOrderAndIsolatesFailures() {
        String tmpA = "tmp/1001/a.jpg";
        String tmpB = "tmp/1001/b.jpg";
        String tmpC = "tmp/1001/c.jpg";
        String finalA = "1001/a.jpg";
        String finalB = "1001/b.jpg";
        String finalC = "1001/c.jpg";
        // a、c 正常；b 的临时对象不存在
        when(minioUtil.statObject(finalA)).thenReturn(null);
        when(minioUtil.statObject(finalC)).thenReturn(null);
        when(minioUtil.statObject(finalB)).thenReturn(null);
        StatObjectResponse statA = stat();
        StatObjectResponse statC = stat();
        when(minioUtil.statObject(tmpA)).thenReturn(statA);
        when(minioUtil.statObject(tmpB)).thenReturn(null);
        when(minioUtil.statObject(tmpC)).thenReturn(statC);

        List<FilePromoteItem> items = service.promote(
                new FilePromoteRequest(1001L, List.of(tmpA, tmpB, tmpC)));

        assertEquals(3, items.size());
        // 顺序按请求，而不是按完成顺序
        assertEquals(tmpA, items.get(0).tmpObjectName());
        assertEquals(tmpB, items.get(1).tmpObjectName());
        assertEquals(tmpC, items.get(2).tmpObjectName());
        assertTrue(items.get(0).succeeded());
        assertFalse(items.get(1).succeeded());
        assertEquals(UploadApiStatus.FILE_NOT_FOUND.getCode(), items.get(1).code());
        assertTrue(items.get(2).succeeded());
        verify(minioUtil).copyObject(tmpA, finalA);
        verify(minioUtil).copyObject(tmpC, finalC);
        verify(minioUtil, never()).copyObject(eq(tmpB), anyString());
    }
}
