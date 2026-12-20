package com.weave.user.service.impl;

import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.UploadFeignClient;
import com.weave.user.model.dto.UpdateUserInfoDto;
import com.weave.user.model.eunms.UserApiStatus;
import com.weave.user.service.UserInfoService;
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

@DisplayName("头像确认：tmp/ 转正后写入 user_info.avatar")
class AvatarUploadServiceImplTest {

    private static final Long USER_ID = 1L;
    private static final String TMP = "tmp/1/new.jpg";
    private static final String FINAL = "1/new.jpg";

    private MinioUtil minioUtil;
    private UserInfoService userInfoService;
    private UploadFeignClient uploadFeignClient;
    private AvatarUploadServiceImpl service;

    @BeforeEach
    void setUp() {
        minioUtil = mock(MinioUtil.class);
        userInfoService = mock(UserInfoService.class);
        uploadFeignClient = mock(UploadFeignClient.class);
        service = new AvatarUploadServiceImpl(minioUtil, userInfoService, uploadFeignClient);
    }

    @Test
    @DisplayName("tmp/ Key：先转正再写入正式 Key")
    void confirmPromotesTmpKey() {
        when(uploadFeignClient.promote(any(FilePromoteRequest.class)))
                .thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));
        when(userInfoService.getUserBriefDtoById(USER_ID)).thenReturn(UserBriefDto.builder().id(USER_ID).build());

        String path = service.confirm(USER_ID, TMP);

        assertEquals(FINAL, path);
        ArgumentCaptor<FilePromoteRequest> promoteCaptor = ArgumentCaptor.forClass(FilePromoteRequest.class);
        verify(uploadFeignClient).promote(promoteCaptor.capture());
        assertEquals(USER_ID, promoteCaptor.getValue().userId());
        assertEquals(List.of(TMP), promoteCaptor.getValue().objectNames());

        ArgumentCaptor<UpdateUserInfoDto> updateCaptor = ArgumentCaptor.forClass(UpdateUserInfoDto.class);
        verify(userInfoService).updateUser(updateCaptor.capture());
        assertEquals(FINAL, updateCaptor.getValue().getAvatar());
    }

    @Test
    @DisplayName("已是正式 Key：不再转正（重复确认幂等）")
    void confirmAcceptsFinalKeyWithoutPromote() {
        when(userInfoService.getUserBriefDtoById(USER_ID)).thenReturn(UserBriefDto.builder().id(USER_ID).build());

        assertEquals(FINAL, service.confirm(USER_ID, FINAL));
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("别人的 tmp/ Key 拒绝，不发起转正")
    void confirmRejectsOtherUsersTmpKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, "tmp/2/a.jpg"));
        assertEquals(UserApiStatus.NOT_OWNER, ex.getStatus());
        verifyNoInteractions(uploadFeignClient);
    }

    @Test
    @DisplayName("别人的正式 Key 拒绝")
    void confirmRejectsOtherUsersFinalKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, "2/a.jpg"));
        assertEquals(UserApiStatus.NOT_OWNER, ex.getStatus());
    }

    @Test
    @DisplayName("转正失败（临时对象不存在）映射为 AVATAR_NOT_UPLOADED")
    void confirmMapsPromoteFailure() {
        when(uploadFeignClient.promote(any()))
                .thenReturn(List.of(FilePromoteItem.failure(TMP, 404, "文件不存在或尚未上传完成")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, TMP));
        assertEquals(UserApiStatus.AVATAR_NOT_UPLOADED, ex.getStatus());
        verify(userInfoService, never()).updateUser(any());
    }

    @Test
    @DisplayName("file-service 不可用 → AVATAR_UPLOAD_UNAVAILABLE，不写库")
    void confirmMapsServiceFailure() {
        when(uploadFeignClient.promote(any())).thenThrow(new RuntimeException("timeout"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, TMP));
        assertEquals(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE, ex.getStatus());
        verify(userInfoService, never()).updateUser(any());
    }

    @Test
    @DisplayName("换头像时删除被替换的旧头像")
    void confirmRemovesPreviousAvatar() {
        when(minioUtil.deleteFile("1/old.jpg")).thenReturn(true);
        when(userInfoService.getUserBriefDtoById(USER_ID))
                .thenReturn(UserBriefDto.builder().id(USER_ID).avatar("1/old.jpg").build());

        service.confirm(USER_ID, FINAL);

        verify(minioUtil).deleteFile("1/old.jpg");
    }

    @Test
    @DisplayName("旧头像不属于本人前缀时不删除")
    void confirmKeepsForeignPreviousAvatar() {
        when(userInfoService.getUserBriefDtoById(USER_ID))
                .thenReturn(UserBriefDto.builder().id(USER_ID).avatar("2/other.jpg").build());

        service.confirm(USER_ID, FINAL);

        verify(minioUtil, never()).deleteFile(anyString());
    }

    @Test
    @DisplayName("路径穿越被拒")
    void confirmRejectsPathTraversal() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(USER_ID, "tmp/1/../2/a.jpg"));
        assertEquals(UserApiStatus.INVALID_PARAM, ex.getStatus());
    }

    @Test
    @DisplayName("未登录被拒")
    void confirmRejectsAnonymous() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.confirm(null, TMP));
        assertEquals(UserApiStatus.UNAUTHORIZED, ex.getStatus());
    }
}