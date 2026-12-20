package com.weave.user.service.impl;

import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.model.model.dto.file.UploadPurpose;
import com.weave.user.config.AvatarUploadProperties;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.UploadFeignClient;
import com.weave.user.model.dto.UpdateUserInfoDto;
import com.weave.user.model.eunms.UserApiStatus;
import com.weave.user.service.UserInfoService;
import io.minio.StatObjectResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AvatarUploadServiceImplTest {

    private static final Long USER_ID = 1L;
    private static final String TMP = "tmp/avatar/1/new.jpg";
    private static final String FINAL = "avatar/1/new.jpg";

    private MinioUtil minioUtil;
    private UserInfoService userInfoService;
    private AvatarUploadProperties properties;
    private UploadFeignClient uploadFeignClient;
    private AvatarUploadServiceImpl service;

    @BeforeEach
    void setUp() {
        minioUtil = mock(MinioUtil.class);
        userInfoService = mock(UserInfoService.class);
        uploadFeignClient = mock(UploadFeignClient.class);
        properties = new AvatarUploadProperties();
        service = new AvatarUploadServiceImpl(minioUtil, userInfoService, properties, uploadFeignClient);
    }

    private StatObjectResponse stat(long size, String contentType) {
        StatObjectResponse stat = mock(StatObjectResponse.class);
        when(stat.size()).thenReturn(size);
        when(stat.contentType()).thenReturn(contentType);
        return stat;
    }

    @Test
    @DisplayName("confirm：tmp/ Key 先转正再写库，返回正式 Key")
    void confirmPromotesTmpKey() {
        when(uploadFeignClient.promote(any(FilePromoteRequest.class)))
                .thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));
        StatObjectResponse existing = stat(2048L, "image/jpeg");
        when(minioUtil.statObject(FINAL)).thenReturn(existing);
        when(userInfoService.getUserBriefDtoById(USER_ID)).thenReturn(UserBriefDto.builder().id(USER_ID).build());

        String path = service.confirm(USER_ID, TMP);

        assertEquals(FINAL, path);
        ArgumentCaptor<FilePromoteRequest> promoteCaptor = ArgumentCaptor.forClass(FilePromoteRequest.class);
        verify(uploadFeignClient).promote(promoteCaptor.capture());
        assertEquals(USER_ID, promoteCaptor.getValue().userId());
        assertEquals(UploadPurpose.AVATAR, promoteCaptor.getValue().purpose());
        assertEquals(List.of(TMP), promoteCaptor.getValue().objectNames());

        ArgumentCaptor<UpdateUserInfoDto> updateCaptor = ArgumentCaptor.forClass(UpdateUserInfoDto.class);
        verify(userInfoService).updateUser(updateCaptor.capture());
        assertEquals(FINAL, updateCaptor.getValue().getAvatar());
    }

    @Test
    @DisplayName("confirm：已经是正式 Key 时不再转正")
    void confirmAcceptsFinalKeyWithoutPromote() {
        StatObjectResponse existing = stat(2048L, "image/png");
        when(minioUtil.statObject(FINAL)).thenReturn(existing);
        when(userInfoService.getUserBriefDtoById(USER_ID)).thenReturn(UserBriefDto.builder().id(USER_ID).build());

        assertEquals(FINAL, service.confirm(USER_ID, FINAL));
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("confirm：别人的 tmp/ Key 拒绝，不发起转正")
    void confirmRejectsOtherUsersTmpKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, "tmp/avatar/2/a.jpg"));
        assertEquals(UserApiStatus.NOT_OWNER, ex.getStatus());
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("confirm：别人的正式 Key 拒绝")
    void confirmRejectsOtherUsersFinalKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, "avatar/2/a.jpg"));
        assertEquals(UserApiStatus.NOT_OWNER, ex.getStatus());
    }

    @Test
    @DisplayName("confirm：转正后对象不存在 → AVATAR_NOT_UPLOADED")
    void confirmRejectsMissingObject() {
        when(minioUtil.statObject(FINAL)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, FINAL));
        assertEquals(UserApiStatus.AVATAR_NOT_UPLOADED, ex.getStatus());
    }

    @Test
    @DisplayName("confirm：转正失败（临时对象不存在）映射为 AVATAR_NOT_UPLOADED")
    void confirmMapsPromoteFailure() {
        when(uploadFeignClient.promote(any()))
                .thenReturn(List.of(FilePromoteItem.failure(TMP, 404, "文件不存在或尚未上传完成")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, TMP));
        assertEquals(UserApiStatus.AVATAR_NOT_UPLOADED, ex.getStatus());
        verify(minioUtil, never()).deleteFile(anyString());
    }

    @Test
    @DisplayName("confirm：file-service 不可用 → AVATAR_UPLOAD_UNAVAILABLE")
    void confirmMapsServiceFailure() {
        when(uploadFeignClient.promote(any())).thenThrow(new RuntimeException("timeout"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, TMP));
        assertEquals(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE, ex.getStatus());
    }

    @Test
    @DisplayName("confirm：更新头像并删除被替换的旧头像")
    void confirmUpdatesAvatarAndRemovesPrevious() {
        StatObjectResponse existing = stat(2048L, "image/jpeg");
        when(minioUtil.statObject(FINAL)).thenReturn(existing);
        when(minioUtil.deleteFile("avatar/1/old.jpg")).thenReturn(true);
        when(userInfoService.getUserBriefDtoById(USER_ID))
                .thenReturn(UserBriefDto.builder().id(USER_ID).avatar("avatar/1/old.jpg").build());

        service.confirm(USER_ID, FINAL);

        verify(minioUtil).deleteFile("avatar/1/old.jpg");
    }

    @Test
    @DisplayName("历史头像（根路径 UUID）不在本用户前缀下，不删除")
    void confirmKeepsLegacyAvatar() {
        StatObjectResponse existing = stat(2048L, "image/jpeg");
        when(minioUtil.statObject(FINAL)).thenReturn(existing);
        when(userInfoService.getUserBriefDtoById(USER_ID))
                .thenReturn(UserBriefDto.builder().id(USER_ID).avatar("legacy-uuid.jpg").build());

        service.confirm(USER_ID, FINAL);

        verify(minioUtil, never()).deleteFile("legacy-uuid.jpg");
    }

    @Test
    @DisplayName("大小超限：删除对象、不写库")
    void confirmDeletesObjectWhenSizeInvalid() {
        StatObjectResponse tooLarge = stat(5L * 1024 * 1024, "image/jpeg");
        when(minioUtil.statObject(FINAL)).thenReturn(tooLarge);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, FINAL));

        assertEquals(UserApiStatus.AVATAR_SIZE_TOO_LARGE, ex.getStatus());
        verify(minioUtil).deleteFile(FINAL);
        verify(userInfoService, never()).updateUser(any());
    }

    @Test
    @DisplayName("类型不在白名单：删除对象")
    void confirmDeletesObjectWhenTypeInvalid() {
        StatObjectResponse wrongType = stat(1024L, "image/svg+xml");
        when(minioUtil.statObject(FINAL)).thenReturn(wrongType);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, FINAL));

        assertEquals(UserApiStatus.AVATAR_FORMAT_ERROR, ex.getStatus());
        verify(minioUtil).deleteFile(FINAL);
    }

    @Test
    @DisplayName("开关关闭时拒绝")
    void confirmRejectsWhenDisabled() {
        properties.setEnabled(false);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, TMP));
        assertEquals(UserApiStatus.AVATAR_UPLOAD_DISABLED, ex.getStatus());
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("路径穿越被拒")
    void confirmRejectsPathTraversal() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, "tmp/avatar/1/../2/a.jpg"));
        assertEquals(UserApiStatus.INVALID_PARAM, ex.getStatus());
    }
}
