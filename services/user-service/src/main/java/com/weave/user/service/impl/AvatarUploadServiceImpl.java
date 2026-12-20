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
import com.weave.user.service.AvatarUploadService;
import com.weave.user.service.UserInfoService;
import io.minio.StatObjectResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;

/**
 * 头像直传确认实现。
 * <p>
 * 链路：前端 → {@code POST /api/file/presign}（purpose=AVATAR，返回 {@code tmp/avatar/...}）
 * → 直传对象存储 → {@code POST /api/user/avatar/confirm}（本实现）：
 * <ol>
 *   <li>把 {@code tmp/} Key 交给 file-service 转正为 {@code avatar/{userId}/...}（幂等）；</li>
 *   <li>stat 复核大小与类型，不合规直接删除；</li>
 *   <li>写入 {@code user_info.avatar} 并删除被替换掉的旧头像。</li>
 * </ol>
 * 未确认的对象停在 {@code tmp/} 下，由桶生命周期兜底，不需要登记表。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AvatarUploadServiceImpl implements AvatarUploadService {

    private static final String TMP_PREFIX = "tmp/";

    private final MinioUtil minioUtil;
    private final UserInfoService userInfoService;
    private final AvatarUploadProperties properties;
    private final UploadFeignClient uploadFeignClient;

    @Override
    public String confirm(Long userId, String objectName) {
        if (!properties.isEnabled()) {
            throw new BusinessException(UserApiStatus.AVATAR_UPLOAD_DISABLED);
        }
        if (userId == null) {
            throw new BusinessException(UserApiStatus.UNAUTHORIZED);
        }
        if (!StringUtils.hasText(objectName) || objectName.contains("..")) {
            throw new BusinessException(UserApiStatus.INVALID_PARAM);
        }

        String finalObjectName = resolveFinalObjectName(userId, objectName);

        StatObjectResponse stat = minioUtil.statObject(finalObjectName);
        if (stat == null) {
            throw new BusinessException(UserApiStatus.AVATAR_NOT_UPLOADED);
        }

        try {
            validateTypeAndSize(normalizeContentType(stat.contentType()), stat.size());
        } catch (BusinessException e) {
            // 不合规的文件直接删除，避免占用存储
            minioUtil.deleteFile(finalObjectName);
            throw e;
        }

        String previous = currentAvatar(userId);
        userInfoService.updateUser(UpdateUserInfoDto.builder()
                .id(userId)
                .avatar(finalObjectName)
                .build());

        deletePreviousAvatar(previous, finalObjectName, userId);

        log.info("头像直传确认完成: userId={}, objectName={}, size={}",
                userId, finalObjectName, stat.size());
        return finalObjectName;
    }

    /**
     * 确定最终头像 Key：{@code tmp/} 开头的先转正，已经是正式 Key 的直接沿用。
     */
    private String resolveFinalObjectName(Long userId, String objectName) {
        if (isTmpKey(objectName)) {
            if (!isTmpOwnedBy(objectName, userId)) {
                throw new BusinessException(UserApiStatus.NOT_OWNER);
            }
            List<FilePromoteItem> items;
            try {
                items = uploadFeignClient.promote(
                        new FilePromoteRequest(userId, UploadPurpose.AVATAR, List.of(objectName)));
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
        if (!isOwnedBy(objectName, userId)) {
            throw new BusinessException(UserApiStatus.NOT_OWNER);
        }
        return objectName;
    }

    private BusinessException mapPromoteFailure(List<FilePromoteItem> items) {
        if (items == null || items.isEmpty()) {
            return new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        }
        FilePromoteItem item = items.get(0);
        return switch (item.code()) {
            case 404 -> new BusinessException(UserApiStatus.AVATAR_NOT_UPLOADED);
            case 403 -> new BusinessException(UserApiStatus.NOT_OWNER);
            case 400 -> new BusinessException(UserApiStatus.AVATAR_FORMAT_ERROR);
            default -> new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        };
    }

    private void validateTypeAndSize(String contentType, long size) {
        if (contentType == null || !properties.getAllowedTypes().contains(contentType)) {
            throw new BusinessException(UserApiStatus.AVATAR_FORMAT_ERROR);
        }
        if (size <= 0) {
            throw new BusinessException(UserApiStatus.FILE_EMPTY);
        }
        if (size > properties.getMaxSize().toBytes()) {
            throw new BusinessException(UserApiStatus.AVATAR_SIZE_TOO_LARGE);
        }
    }

    private boolean isTmpKey(String objectName) {
        return objectName.startsWith(TMP_PREFIX + prefix());
    }

    private boolean isTmpOwnedBy(String objectName, Long userId) {
        return objectName.startsWith(TMP_PREFIX + prefix() + userId + "/");
    }

    private boolean isOwnedBy(String objectName, Long userId) {
        return objectName.startsWith(prefix() + userId + "/");
    }

    private String prefix() {
        String prefix = properties.getKeyPrefix();
        if (!StringUtils.hasText(prefix)) {
            return "avatar/";
        }
        return prefix.endsWith("/") ? prefix : prefix + "/";
    }

    private String normalizeContentType(String contentType) {
        if (contentType == null) {
            return null;
        }
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        int semicolon = normalized.indexOf(';');
        return semicolon >= 0 ? normalized.substring(0, semicolon).trim() : normalized;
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
     * <p>
     * 只删本用户前缀下的对象；历史头像（根路径 UUID）与默认头像不动。
     */
    private void deletePreviousAvatar(String previous, String current, Long userId) {
        if (!StringUtils.hasText(previous) || previous.equals(current) || !isOwnedBy(previous, userId)) {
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
