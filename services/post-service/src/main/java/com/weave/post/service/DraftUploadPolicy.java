package com.weave.post.service;

import com.weave.post.config.DirectUploadProperties;
import com.weave.post.exception.BusinessException;
import com.weave.post.model.enums.DraftApiStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 草稿直传对象的**验收**策略（兜底层）。
 * <p>
 * 签发侧的唯一真相在 file-service（允许类型、大小上限由它决定）；这里保留一份最小校验是为了两件事：
 * <ol>
 *   <li>保存草稿时用本地 {@code statObject} 复核，避免把「一次批量校验」变成 N 次跨服务 RPC；</li>
 *   <li>签发侧配置被绕过或写错时，仍有一道兜底。</li>
 * </ol>
 * <p>
 * Key 布局与签发侧共享同一份契约：正式 {@code {userId}/{uuid}.{ext}}、
 * 临时 {@code tmp/{userId}/{uuid}.{ext}}，不含任何业务前缀。
 */
@Component
@RequiredArgsConstructor
public class DraftUploadPolicy {

    /**
     * 临时对象前缀：与 file-service 的签发规则一致，正式 Key 原样拼在它后面
     */
    private static final String TMP_PREFIX = "tmp/";

    private final DirectUploadProperties properties;

    /**
     * 归一化 MIME 类型：去空白、小写、去掉 {@code ;} 之后的参数
     */
    public String normalizeContentType(String contentType) {
        if (contentType == null) {
            return null;
        }
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        int semicolon = normalized.indexOf(';');
        return semicolon >= 0 ? normalized.substring(0, semicolon).trim() : normalized;
    }

    /**
     * 校验 MIME 类型是否在白名单内
     */
    public void validateType(String contentType) {
        if (!isImage(contentType) && !isVideo(contentType)) {
            throw new BusinessException(DraftApiStatus.INVALID_FILE_TYPE);
        }
    }

    /**
     * 校验类型与大小；size 为对象存储 stat 返回的实测字节数
     */
    public void validateTypeAndSize(String contentType, long size) {
        boolean image = isImage(contentType);
        if (!image && !isVideo(contentType)) {
            throw new BusinessException(DraftApiStatus.INVALID_FILE_TYPE);
        }
        long maxBytes = image
                ? properties.getMaxImageSize().toBytes()
                : properties.getMaxVideoSize().toBytes();
        if (size <= 0) {
            throw new BusinessException(DraftApiStatus.FILE_EMPTY);
        }
        if (size > maxBytes) {
            throw new BusinessException(DraftApiStatus.FILE_TOO_LARGE);
        }
    }

    private boolean isImage(String contentType) {
        return contentType != null && properties.getAllowedImageTypes().contains(contentType);
    }

    private boolean isVideo(String contentType) {
        return contentType != null && properties.getAllowedVideoTypes().contains(contentType);
    }

    /**
     * 是否为临时 Key（{@code tmp/...}）：需要先转正才能落库
     */
    public boolean isTmpKey(String objectName) {
        return objectName != null && objectName.startsWith(TMP_PREFIX);
    }

    /**
     * 临时 Key 是否属于指定用户（{@code tmp/{userId}/...}）
     */
    public boolean isTmpOwnedBy(String objectName, Long userId) {
        return objectName != null && userId != null
                && objectName.startsWith(TMP_PREFIX + userId + "/");
    }

    /**
     * 临时 Key 映射为正式 Key：去掉 {@code tmp/}。映射确定，重复确认只会得到同一个 Key。
     */
    public String toFinalObjectName(String tmpObjectName) {
        if (!isTmpKey(tmpObjectName)) {
            throw new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
        }
        return tmpObjectName.substring(TMP_PREFIX.length());
    }

    /**
     * 是否属于指定用户的正式 Key（{@code {userId}/...}，不含 tmp/）
     */
    public boolean isOwnedBy(String objectName, Long userId) {
        if (objectName == null || userId == null || isTmpKey(objectName)) {
            return false;
        }
        return objectName.startsWith(userId + "/");
    }
}
