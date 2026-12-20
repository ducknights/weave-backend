package com.weave.user.service.impl;

import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.UploadFeignClient;
import com.weave.user.model.dto.UpdateUserInfoDto;
import com.weave.user.model.eunms.UserApiStatus;
import com.weave.user.service.AvatarUploadService;
import com.weave.user.service.UserInfoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 头像直传确认实现。
 * <p>
 * 链路：前端 → {@code POST /api/file/avatar/presign}（file-service，返回 {@code tmp/{userId}/...}）
 * → 直传对象存储 → {@code POST /api/user/avatar/confirm}（本实现）：
 * <ol>
 *   <li>把 {@code tmp/} Key 交给 file-service 转正为 {@code {userId}/...}（幂等）；</li>
 *   <li>写入 {@code user_info.avatar}；</li>
 *   <li>删除被替换掉的旧头像。</li>
 * </ol>
 * 不做类型/大小复核——那是签发侧的职责；本服务也因此不持有任何上传配置。
 * 未确认的对象停在 {@code tmp/} 下，由桶生命周期兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AvatarUploadServiceImpl implements AvatarUploadService {

    private static final String TMP_PREFIX = "tmp/";

    private final MinioUtil minioUtil;
    private final UserInfoService userInfoService;
    private final UploadFeignClient uploadFeignClient;

    @Override
    public String confirm(Long userId, String objectName) {
        if (userId == null) {
            throw new BusinessException(UserApiStatus.UNAUTHORIZED);
        }
        if (!StringUtils.hasText(objectName) || objectName.contains("..")) {
            throw new BusinessException(UserApiStatus.INVALID_PARAM);
        }

        String finalObjectName = resolveFinalObjectName(userId, objectName);

        String previous = currentAvatar(userId);
        userInfoService.updateUser(UpdateUserInfoDto.builder()
                .id(userId)
                .avatar(finalObjectName)
                .build());

        deletePreviousAvatar(previous, finalObjectName, userId);

        log.info("头像直传确认完成: userId={}, objectName={}", userId, finalObjectName);
        return finalObjectName;
    }

    /**
     * 确定最终头像 Key：{@code tmp/} 开头的先转正，已经是正式 Key 的直接沿用（重复确认幂等）。
     */
    private String resolveFinalObjectName(Long userId, String objectName) {
        if (!isTmpKey(objectName)) {
            requireOwned(objectName, userId);
            return objectName;
        }
        requireOwned(objectName, userId);
        List<FilePromoteItem> items;
        try {
            items = uploadFeignClient.promote(new FilePromoteRequest(userId, List.of(objectName)));
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("头像转正调用失败: userId={}, objectName={}", userId, objectName, e);
            throw new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        }
        if (items == null || items.size() != 1 || !items.get(0).succeeded()) {
            throw mapPromoteFailure(items);
        }
        return items.get(0).objectName();
    }

    private BusinessException mapPromoteFailure(List<FilePromoteItem> items) {
        if (items == null || items.isEmpty()) {
            return new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        }
        return switch (items.get(0).code()) {
            case 404 -> new BusinessException(UserApiStatus.AVATAR_NOT_UPLOADED);
            case 403 -> new BusinessException(UserApiStatus.NOT_OWNER);
            case 400 -> new BusinessException(UserApiStatus.AVATAR_FORMAT_ERROR);
            default -> new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        };
    }

    private boolean isTmpKey(String objectName) {
        return objectName.startsWith(TMP_PREFIX);
    }

    /**
     * Key 必须落在当前用户自己的命名空间下（{@code tmp/{userId}/...} 或 {@code {userId}/...}）
     */
    private void requireOwned(String objectName, Long userId) {
        String expected = isTmpKey(objectName) ? TMP_PREFIX + userId + "/" : userId + "/";
        if (!objectName.startsWith(expected)) {
            throw new BusinessException(UserApiStatus.NOT_OWNER);
        }
    }

    /**
     * 读取当前头像路径，失败不影响主流程。
     */
    private String currentAvatar(Long userId) {
        try {
            UserBriefDto user = userInfoService.getUserBriefDtoById(userId);
            return user == null ? null : user.getAvatar();
        } catch (Exception e) {
            log.warn("读取用户当前头像失败，跳过头像清理: userId={}", userId, e);
            return null;
        }
    }

    /**
     * 删除被替换掉的旧头像，避免换头像累积孤儿对象。
     */
    private void deletePreviousAvatar(String previous, String current, Long userId) {
        if (!StringUtils.hasText(previous) || previous.equals(current)
                || isTmpKey(previous) || !previous.startsWith(userId + "/")) {
            return;
        }
        try {
            if (minioUtil.deleteFile(previous)) {
                log.info("已删除旧头像: userId={}, objectName={}", userId, previous);
            }
        } catch (Exception e) {
            log.warn("删除旧头像失败（不影响本次更新）: userId={}, objectName={}", userId, previous, e);
        }
    }
}