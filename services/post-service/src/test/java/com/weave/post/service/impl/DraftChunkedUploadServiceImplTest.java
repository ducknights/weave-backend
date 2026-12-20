package com.weave.post.service.impl;

import com.weave.post.config.DirectUploadProperties;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.mapper.DraftUploadRecordMapper;
import com.weave.post.model.dto.MultipartAbortDto;
import com.weave.post.model.dto.MultipartCompleteDto;
import com.weave.post.model.dto.MultipartInitDto;
import com.weave.post.model.dto.MultipartPartDto;
import com.weave.post.model.dto.MultipartPartsDto;
import com.weave.post.model.entity.DraftUploadRecord;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.model.vo.MultipartInitVo;
import com.weave.post.model.vo.MultipartPartVo;
import com.weave.post.service.DraftUploadPolicy;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.MultipartCompleteRequest;
import com.weave.model.model.dto.file.MultipartInitRequest;
import com.weave.model.model.dto.file.MultipartInitResult;
import com.weave.model.model.dto.file.MultipartPartItem;
import com.weave.model.model.dto.file.MultipartPartsRequest;
import feign.FeignException;
import io.minio.StatObjectResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内容服务侧的分片测试：会话（create/parts/complete/abort）在 file-service，这里只验
 * 「登记 → 复核 → 失败清理」的本地行为。
 */
class DraftChunkedUploadServiceImplTest {

    private static final long MB = 1024L * 1024L;

    private MinioUtil minioUtil;
    private DraftUploadRecordMapper uploadRecordMapper;
    private UploadFeignClient uploadFeignClient;
    private DraftChunkedUploadServiceImpl service;

    @BeforeEach
    void setUp() {
        minioUtil = mock(MinioUtil.class);
        uploadRecordMapper = mock(DraftUploadRecordMapper.class);
        uploadFeignClient = mock(UploadFeignClient.class);
        DirectUploadProperties properties = new DirectUploadProperties();
        service = new DraftChunkedUploadServiceImpl(
                minioUtil, uploadRecordMapper, new DraftUploadPolicy(properties), uploadFeignClient);
    }

    @Test
    void initShouldRegisterPendingRecordWithRemotePlan() {
        when(uploadFeignClient.initMultipart(any(MultipartInitRequest.class)))
                .thenReturn(new MultipartInitResult("res/1001/202609/a.mp4", "upload-id",
                        5 * MB, 12, 600));

        MultipartInitVo vo = service.init(1001L, video(60 * MB));

        assertEquals("res/1001/202609/a.mp4", vo.getObjectName());
        assertEquals("upload-id", vo.getUploadId());
        assertEquals(5 * MB, vo.getPartSize());
        assertEquals(12, vo.getPartCount());
        assertEquals(600, vo.getExpiresIn());

        ArgumentCaptor<MultipartInitRequest> requestCaptor = ArgumentCaptor.forClass(MultipartInitRequest.class);
        verify(uploadFeignClient).initMultipart(requestCaptor.capture());
        assertEquals(1001L, requestCaptor.getValue().userId());
        assertEquals(60 * MB, requestCaptor.getValue().size());

        ArgumentCaptor<DraftUploadRecord> captor = ArgumentCaptor.forClass(DraftUploadRecord.class);
        verify(uploadRecordMapper).insert(captor.capture());
        assertEquals("PENDING", captor.getValue().getStatus());
        assertEquals(60 * MB, captor.getValue().getFileSize());
        assertEquals("res/1001/202609/a.mp4", captor.getValue().getObjectName());
    }

    @Test
    void initShouldMapRemoteBadRequestToMultipartNotRequired() {
        FeignException badRequest = mock(FeignException.class);
        when(badRequest.status()).thenReturn(400);
        when(uploadFeignClient.initMultipart(any(MultipartInitRequest.class))).thenThrow(badRequest);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.init(1L, video(2 * MB)));

        assertEquals(DraftApiStatus.MULTIPART_NOT_REQUIRED, ex.getStatus());
        verify(uploadRecordMapper, never()).insert(any(DraftUploadRecord.class));
    }

    @Test
    void initShouldRejectUnsupportedTypeLocally() {
        MultipartInitDto dto = video(60 * MB);
        dto.setContentType("application/pdf");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.init(1L, dto));

        assertEquals(DraftApiStatus.INVALID_FILE_TYPE, ex.getStatus());
        verify(uploadFeignClient, never()).initMultipart(any());
    }

    @Test
    void initShouldRejectOversizeVideoLocally() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.init(1L, video(201 * MB)));

        assertEquals(DraftApiStatus.FILE_TOO_LARGE, ex.getStatus());
        verify(uploadFeignClient, never()).initMultipart(any());
    }

    @Test
    void signPartsShouldReturnUrlPerPart() {
        when(uploadFeignClient.signParts(any(MultipartPartsRequest.class))).thenReturn(List.of(
                new MultipartPartItem(1, "http://localhost:9000/part/1", 600),
                new MultipartPartItem(2, "http://localhost:9000/part/2", 600),
                new MultipartPartItem(3, "http://localhost:9000/part/3", 600)));

        List<MultipartPartVo> parts =
                service.signParts(1L, parts("res/1/202609/a.mp4", "upload-id", 1, 2, 3));

        assertEquals(3, parts.size());
        assertEquals(1, parts.get(0).getPartNumber());
        assertEquals("http://localhost:9000/part/1", parts.get(0).getUploadUrl());
        assertEquals("PUT", parts.get(0).getMethod());

        ArgumentCaptor<MultipartPartsRequest> requestCaptor = ArgumentCaptor.forClass(MultipartPartsRequest.class);
        verify(uploadFeignClient).signParts(requestCaptor.capture());
        assertEquals(List.of(1, 2, 3), requestCaptor.getValue().partNumbers());
    }

    @Test
    void signPartsShouldRejectAnotherUsersKeyBeforeCallingRemote() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.signParts(2L, parts("res/1/202609/a.mp4", "upload-id", 1)));

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
        verify(uploadFeignClient, never()).signParts(any());
    }

    @Test
    void completeShouldSubmitPartsAndValidateObject() {
        StatObjectResponse stat = mock(StatObjectResponse.class);
        when(stat.size()).thenReturn(60 * MB);
        when(stat.contentType()).thenReturn("video/mp4");
        when(minioUtil.statObject("res/1/202609/a.mp4")).thenReturn(stat);
        when(uploadFeignClient.completeMultipart(any(MultipartCompleteRequest.class)))
                .thenReturn("res/1/202609/a.mp4");

        String objectName = service.complete(1L, complete("res/1/202609/a.mp4", "upload-id",
                part(1, "\"etag-1\""), part(2, "etag-2")));

        assertEquals("res/1/202609/a.mp4", objectName);

        ArgumentCaptor<MultipartCompleteRequest> requestCaptor =
                ArgumentCaptor.forClass(MultipartCompleteRequest.class);
        verify(uploadFeignClient).completeMultipart(requestCaptor.capture());
        assertEquals(2, requestCaptor.getValue().parts().size());
        assertEquals(1, requestCaptor.getValue().parts().get(0).partNumber());
        assertEquals("\"etag-1\"", requestCaptor.getValue().parts().get(0).etag());
    }

    @Test
    void completeShouldDeleteObjectWhenSizeInvalid() {
        StatObjectResponse stat = mock(StatObjectResponse.class);
        when(stat.size()).thenReturn(300 * MB);
        when(stat.contentType()).thenReturn("video/mp4");
        when(minioUtil.statObject("res/1/202609/a.mp4")).thenReturn(stat);
        when(uploadFeignClient.completeMultipart(any(MultipartCompleteRequest.class)))
                .thenReturn("res/1/202609/a.mp4");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.complete(1L, complete("res/1/202609/a.mp4", "upload-id", part(1, "etag-1"))));

        assertEquals(DraftApiStatus.FILE_TOO_LARGE, ex.getStatus());
        verify(minioUtil).deleteFile("res/1/202609/a.mp4");
        verify(uploadRecordMapper).deleteByObjectName("res/1/202609/a.mp4", 1L);
    }

    @Test
    void completeShouldMapRemoteFailureToSessionInvalid() {
        FeignException badRequest = mock(FeignException.class);
        when(badRequest.status()).thenReturn(400);
        when(uploadFeignClient.completeMultipart(any(MultipartCompleteRequest.class))).thenThrow(badRequest);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.complete(1L, complete("res/1/202609/a.mp4", "upload-id", part(1, "etag-1"))));

        assertEquals(DraftApiStatus.MULTIPART_SESSION_INVALID, ex.getStatus());
        verify(minioUtil, never()).statObject(anyString());
    }

    @Test
    void completeShouldRejectAnotherUsersKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.complete(2L, complete("res/1/202609/a.mp4", "upload-id", part(1, "etag-1"))));

        assertEquals(DraftApiStatus.FILE_ACCESS_DENIED, ex.getStatus());
        verify(uploadFeignClient, never()).completeMultipart(any());
    }

    @Test
    void abortShouldReleaseSessionAndRecord() {
        MultipartAbortDto dto = new MultipartAbortDto();
        dto.setObjectName("res/1/202609/a.mp4");
        dto.setUploadId("upload-id");

        service.abort(1L, dto);

        verify(uploadFeignClient).abortMultipart(any());
        verify(uploadRecordMapper).deleteByObjectName("res/1/202609/a.mp4", 1L);
    }

    private MultipartInitDto video(long size) {
        MultipartInitDto dto = new MultipartInitDto();
        dto.setContentType("video/mp4");
        dto.setSize(size);
        return dto;
    }

    private MultipartPartsDto parts(String objectName, String uploadId, Integer... numbers) {
        MultipartPartsDto dto = new MultipartPartsDto();
        dto.setObjectName(objectName);
        dto.setUploadId(uploadId);
        dto.setPartNumbers(List.of(numbers));
        return dto;
    }

    private MultipartCompleteDto complete(String objectName, String uploadId, MultipartPartDto... parts) {
        MultipartCompleteDto dto = new MultipartCompleteDto();
        dto.setObjectName(objectName);
        dto.setUploadId(uploadId);
        dto.setParts(List.of(parts));
        return dto;
    }

    private MultipartPartDto part(int number, String etag) {
        MultipartPartDto part = new MultipartPartDto();
        part.setPartNumber(number);
        part.setEtag(etag);
        return part;
    }
}
