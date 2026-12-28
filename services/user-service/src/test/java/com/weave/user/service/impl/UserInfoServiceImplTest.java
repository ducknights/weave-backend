package com.weave.user.service.impl;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.rabbitmq.util.MQUtil;
import com.weave.redis.util.RedisUtil;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.ClubFeignClient;
import com.weave.user.feign.PostFeignClient;
import com.weave.user.feign.UploadFeignClient;
import com.weave.user.mapper.UserInfoMapper;
import com.weave.user.model.entity.UserInfo;
import com.weave.user.model.eunms.UserApiStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RedissonClient;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("UserInfoServiceImpl 头像确认：tmp/ 转正后写头像")
class UserInfoServiceImplTest {

    private static final Long USER_ID = 1L;
    private static final String TMP = "tmp/1/new.jpg";
    private static final String FINAL = "1/new.jpg";

    @Mock
    private UserInfoMapper userInfoMapper;
    @Mock
    private RedisUtil redisUtil;
    @Mock
    private MQUtil mqUtil;
    @Mock
    private PostFeignClient postFeignClient;
    @Mock
    private ClubFeignClient clubFeignClient;
    @Mock
    private UploadFeignClient uploadFeignClient;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private TransactionTemplate transactionTemplate;

    @InjectMocks
    private UserInfoServiceImpl userInfoService;

    private void stubSuccessfulUpdate() {
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
        when(userInfoMapper.updateInfo(any(UserInfo.class))).thenReturn(1);
    }

    @Test
    @DisplayName("tmp/ Key：先转正，再在本地事务中写入正式 Key")
    void confirmPromotesTmpKey() {
        when(uploadFeignClient.promote(anyList()))
                .thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));
        stubSuccessfulUpdate();

        String path = userInfoService.resolve(USER_ID, TMP);

        assertEquals(FINAL, path);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> promoteCaptor = ArgumentCaptor.forClass(List.class);
        verify(uploadFeignClient).promote(promoteCaptor.capture());
        assertEquals(List.of(TMP), promoteCaptor.getValue());

        ArgumentCaptor<UserInfo> updateCaptor = ArgumentCaptor.forClass(UserInfo.class);
        verify(userInfoMapper).updateInfo(updateCaptor.capture());
        assertEquals(USER_ID, updateCaptor.getValue().getId());
        assertEquals(FINAL, updateCaptor.getValue().getAvatar());
        verify(transactionTemplate).executeWithoutResult(any());
    }

    @Test
    @DisplayName("已是自己的正式 Key：不调用转正，仍然写入头像（重复确认幂等）")
    void confirmAcceptsFinalKeyWithoutPromote() {
        stubSuccessfulUpdate();

        String path = userInfoService.resolve(USER_ID, FINAL);

        assertEquals(FINAL, path);
        verifyNoInteractions(uploadFeignClient);
        ArgumentCaptor<UserInfo> updateCaptor = ArgumentCaptor.forClass(UserInfo.class);
        verify(userInfoMapper).updateInfo(updateCaptor.capture());
        assertEquals(FINAL, updateCaptor.getValue().getAvatar());
    }

    @Test
    @DisplayName("别人的 tmp/ Key 拒绝，不发起转正也不写库")
    void confirmRejectsOtherUsersTmpKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> userInfoService.resolve(USER_ID, "tmp/2/a.jpg"));
        assertEquals(UserApiStatus.NOT_OWNER, ex.getStatus());
        verifyNoInteractions(uploadFeignClient, userInfoMapper, transactionTemplate);
    }

    @Test
    @DisplayName("别人的正式 Key 拒绝，不写库")
    void confirmRejectsOtherUsersFinalKey() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> userInfoService.resolve(USER_ID, "2/a.jpg"));
        assertEquals(UserApiStatus.NOT_OWNER, ex.getStatus());
        verifyNoInteractions(uploadFeignClient, userInfoMapper, transactionTemplate);
    }

    @Test
    @DisplayName("转正失败（临时对象不存在）映射为 AVATAR_NOT_UPLOADED，不写库")
    void confirmMapsPromoteFailure() {
        when(uploadFeignClient.promote(any()))
                .thenReturn(List.of(FilePromoteItem.failure(TMP, 404)));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> userInfoService.resolve(USER_ID, TMP));
        assertEquals(UserApiStatus.AVATAR_NOT_UPLOADED, ex.getStatus());
        verifyNoInteractions(userInfoMapper, transactionTemplate);
    }

    @Test
    @DisplayName("file-service 不可用 → AVATAR_UPLOAD_UNAVAILABLE，不写库")
    void confirmMapsServiceFailure() {
        when(uploadFeignClient.promote(any())).thenThrow(new RuntimeException("timeout"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> userInfoService.resolve(USER_ID, TMP));
        assertEquals(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE, ex.getStatus());
        verifyNoInteractions(userInfoMapper, transactionTemplate);
    }

    @Test
    @DisplayName("路径穿越被拒，不发起远程调用")
    void confirmRejectsPathTraversal() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> userInfoService.resolve(USER_ID, "tmp/1/../2/a.jpg"));
        assertEquals(UserApiStatus.INVALID_PARAM, ex.getStatus());
        verifyNoInteractions(uploadFeignClient, userInfoMapper, transactionTemplate);
    }

    @Test
    @DisplayName("空白 Key 和未登录被拒")
    void confirmRejectsBlankOrAnonymous() {
        assertEquals(UserApiStatus.INVALID_PARAM,
                assertThrows(BusinessException.class,
                        () -> userInfoService.resolve(USER_ID, " ")).getStatus());
        assertEquals(UserApiStatus.UNAUTHORIZED,
                assertThrows(BusinessException.class,
                        () -> userInfoService.resolve(null, TMP)).getStatus());
        verifyNoInteractions(uploadFeignClient, userInfoMapper, transactionTemplate);
    }

    @Test
    @DisplayName("写库失败时抛 DATABASE_ERROR")
    void confirmMapsDatabaseFailure() {
        when(uploadFeignClient.promote(any()))
                .thenReturn(List.of(FilePromoteItem.success(TMP, FINAL)));
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
        when(userInfoMapper.updateInfo(any(UserInfo.class))).thenReturn(0);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> userInfoService.resolve(USER_ID, TMP));
        assertEquals(UserApiStatus.DATABASE_ERROR, ex.getStatus());
        verify(transactionTemplate).executeWithoutResult(any());
    }

    @Test
    @DisplayName("远程转正不进数据库事务；缓存清除通过代理注解在 resolve 上生效")
    void resolveKeepsPromoteOutsideTransactionAndEvictsCache() throws Exception {
        Method resolve = UserInfoServiceImpl.class.getMethod("resolve", Long.class, String.class);
        assertFalse(resolve.isAnnotationPresent(Transactional.class));
        assertTrue(resolve.isAnnotationPresent(CacheEvict.class));

        Method updateUser = UserInfoServiceImpl.class.getMethod("updateUser",
                com.weave.user.model.dto.UpdateUserInfoDto.class);
        assertTrue(updateUser.isAnnotationPresent(Transactional.class));
        assertTrue(updateUser.isAnnotationPresent(CacheEvict.class));
    }
}
