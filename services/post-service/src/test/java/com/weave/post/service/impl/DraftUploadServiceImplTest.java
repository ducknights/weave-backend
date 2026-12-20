package com.weave.post.service.impl;

import com.weave.post.config.DirectUploadProperties;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.mapper.DraftUploadRecordMapper;
import com.weave.post.model.entity.DraftUploadRecord;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.FileObjectInfo;
import com.weave.post.model.vo.PresignFileVo;
import com.weave.post.service.DraftUploadPolicy;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.FilePresignItem;
import com.weave.model.model.dto.file.FilePresignRequest;
import feign.FeignException;
import io.minio.StatObjectResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
 * 内容服务侧的直传测试：签发走 Feign（mock），登记表、校验、清理验本地行为。
 */
class DraftUploadServiceImplTest {

    private MinioUtil minioUtil;
    private DraftUploadRecordMapper uploadRecordMapper;
    private UploadFeignClient uploadFeignClient;
    private DraftUploadServiceImpl service;

    @BeforeEach
    void setUp() {
        minioUtil = mock(MinioUtil.class);
        uploadRecordMapper = mock(DraftUploadRecordMapper.class);
        uploadFeignClient = mock(UploadFeignClient.class);
        DirectUploadProperties properties = new DirectUploadProperties();
        service = new DraftUploadServiceImpl(
                minioUtil, properties, uploadRecordMapper, new DraftUploadPolicy(properties), uploadFeignClient);
    }

    @Test
    void presignShouldDelegateToUploadServiceAndRecordPending() {
        when(uploadFeignClient.presign(any(FilePresignRequest.class))).thenReturn(List.of(
                new FilePresignItem("res/1001/202609/a.jpg", "http://localhost:9000/upload",
                        Map.of("Content-Type", "image/jpeg"), 600)));

        List<PresignFileVo> result = service.presign(1001L, List.of("image/jpeg"));

        assertEquals(1, result.size());
        PresignFileVo vo = result.get(0);
        assertEquals("res/1001/202609/a.jpg", vo.getObjectName());
        assertEquals("http://localhost:9000/upload", vo.getUploadUrl());
        assertEquals("image/jpeg", vo.getHeaders().get("Content-Type"));
        assertEquals(600, vo.getExpiresIn());

        // 签发参数：用途固定为草稿、类型已归一化
        ArgumentCaptor<FilePresignRequest> requestCaptor = ArgumentCaptor.forClass(FilePresignRequest.class);
        verify(uploadFeignClient).presign(requestCaptor.capture());
        assertEquals(1001L, requestCaptor.getValue().userId());
        assertEquals(List.of("image/jpeg"), requestCaptor.getValue().contentTypes());

        // 登记表由内容服务写，保存草稿时才能标记 REFERENCED
        ArgumentCaptor<DraftUploadRecord> captor = ArgumentCaptor.forClass(DraftUploadRecord.class);
        verify(uploadRecordMapper).insert(captor.capture());
        assertEquals("PENDING", captor.getValue().getStatus());
        assertEquals(1001L, captor.getValue().getUserId());
        assertEquals("res/1001/202609/a.jpg", captor.getValue().getObjectName());
    }

    @Test
    void presignShouldRejectUnsupportedTypeWithoutCallingUploadService() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.presign(1L, List.of("application/pdf")));

        assertEquals(DraftApiStatus.INVALID_FILE_TYPE, ex.getStatus());
        verifyNoInteractions(uploadFeignClient);
        verifyNoInteractions(uploadRecordMapper);
    }

    @Test
    void presignShouldValidateAllTypesBeforeInserting() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.presign(1L, List.of("image/jpeg", "application/pdf")));

        assertEquals(DraftApiStatus.INVALID_FILE_TYPE, ex.getStatus());
        verifyNoInteractions(uploadRecordMapper);
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    void presignShouldMapRemoteBadRequestToInvalidFileType() {
        FeignException badRequest = mock(FeignException.class);
        when(badRequest.status()).thenReturn(400);
        when(uploadFeignClient.presign(any(FilePresignRequest.class))).thenThrow(badRequest);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.presign(1L, List.of("image/jpeg")));
        assertEquals(DraftApiStatus.INVALID_FILE_TYPE, ex.getStatus());
        verifyNoInteractions(uploadRecordMapper);
    }

    @Test
    void presignShouldRejectMismatchedItemCount() {
        when(uploadFeignClient.presign(any(FilePresignRequest.class))).thenReturn(List.of());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.presign(1L, List.of("image/jpeg")));
        assertEquals(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE, ex.getStatus());
        verifyNoInteractions(uploadRecordMapper);
    }

    @Test
    void presignShouldMapServerErrorToUnavailable() {
        FeignException serverError = mock(FeignException.class);
        when(serverError.status()).thenReturn(500);
        when(uploadFeignClient.presign(any(FilePresignRequest.class))).thenThrow(serverError);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.presign(1L, List.of("image/jpeg")));
        assertEquals(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE, ex.getStatus());
    }

    @Test
    void validateResourcesShouldRejectOversizeObject() {
        StatObjectResponse stat = mock(StatObjectResponse.class);
        when(stat.size()).thenReturn(11L * 1024 * 1024);
        when(stat.contentType()).thenReturn("image/jpeg");
        when(minioUtil.statObject("res/1/202609/a.jpg")).thenReturn(stat);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.validateResources(1L, List.of("res/1/202609/a.jpg")));

        assertEquals(DraftApiStatus.FILE_TOO_LARGE, ex.getStatus());
        verify(minioUtil).deleteFile("res/1/202609/a.jpg");
    }

    @Test
    void validateResourcesShouldRejectAnotherUsersKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.validateResources(2L, List.of("res/1/202609/a.jpg")));
        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
    }

    @Test
    void validateResourcesShouldRejectMissingObject() {
        when(minioUtil.statObject("res/1/202609/a.jpg")).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.validateResources(1L, List.of("res/1/202609/a.jpg")));
        assertEquals(DraftApiStatus.FILE_NOT_FOUND, ex.getStatus());
    }

    @Test
    void validateResourcesShouldReturnMetadataForValidObject() {
        StatObjectResponse stat = mock(StatObjectResponse.class);
        when(stat.size()).thenReturn(2048L);
        when(stat.contentType()).thenReturn("image/jpeg");
        when(minioUtil.statObject("res/1/202609/a.jpg")).thenReturn(stat);

        Map<String, FileObjectInfo> result =
                service.validateResources(1L, List.of("res/1/202609/a.jpg"));

        assertEquals(1, result.size());
        assertEquals(2048L, result.get("res/1/202609/a.jpg").size());
        assertEquals("image/jpeg", result.get("res/1/202609/a.jpg").contentType());
    }

    @Test
    void validateResourcesShouldRejectNonManagedKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.validateResources(1L, List.of("legacy-uuid.jpg")));

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
    }

    @Test
    void markReferencedShouldUpdateExistingRecord() {
        FileObjectInfo info = new FileObjectInfo("res/1/202609/a.jpg", 1024L, "image/jpeg");
        when(uploadRecordMapper.markReferenced("res/1/202609/a.jpg", 1L)).thenReturn(1);

        service.markReferenced(1L, List.of("res/1/202609/a.jpg"), Map.of("res/1/202609/a.jpg", info));

        verify(uploadRecordMapper).markReferenced(eq("res/1/202609/a.jpg"), eq(1L));
    }

    @Test
    void markUnreferencedShouldSkipLegacyKeys() {
        service.markUnreferenced(1L, List.of("legacy-uuid.jpg"));

        verify(uploadRecordMapper, never()).markUnreferenced(anyString(), anyLong());
    }
}
