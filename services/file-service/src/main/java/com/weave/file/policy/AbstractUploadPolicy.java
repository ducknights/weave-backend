package com.weave.file.policy;

import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 上传策略的公共骨架：前缀归一化、MIME 归一化、扩展名映射、归属判定。
 */
public abstract class AbstractUploadPolicy implements UploadPolicy {

    /**
     * 临时对象前缀。正式 Key 会原样拼在它后面，转正时只需去掉这一层，
     * 所以用途（res/、avatar/）在临时 Key 里也是可识别的。
     */
    protected static final String TMP_PREFIX = "tmp/";

    /**
     * 允许的类型 → 对象 Key 扩展名。既是白名单也是扩展名来源，
     * 配置里的 allowed-* 只能在此集合内收窄，不能放宽（否则无法推导扩展名）。
     */
    protected abstract Map<String, String> extensions();

    /**
     * 配置允许的类型集合
     */
    protected abstract Set<String> allowedTypes();

    /**
     * 该前缀（保证以 / 结尾）
     */
    protected abstract String prefix();

    /**
     * 该类型的大小上限（字节）
     */
    protected abstract long maxBytesFor(String contentType);

    @Override
    public String normalizeContentType(String contentType) {
        if (contentType == null) {
            return null;
        }
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        int semicolon = normalized.indexOf(';');
        return semicolon >= 0 ? normalized.substring(0, semicolon).trim() : normalized;
    }

    @Override
    public void validateType(String contentType) {
        if (contentType == null || !allowedTypes().contains(contentType) || !extensions().containsKey(contentType)) {
            throw new BusinessException(UploadApiStatus.INVALID_FILE_TYPE);
        }
    }

    @Override
    public void validateTypeAndSize(String contentType, long size) {
        validateType(contentType);
        if (size <= 0) {
            throw new BusinessException(UploadApiStatus.FILE_EMPTY);
        }
        if (size > maxBytesFor(contentType)) {
            throw new BusinessException(UploadApiStatus.FILE_TOO_LARGE);
        }
    }

    @Override
    public boolean isManagedKey(String objectName) {
        return objectName != null && objectName.startsWith(prefix());
    }

    @Override
    public String buildTmpObjectName(Long userId, String contentType) {
        return TMP_PREFIX + buildObjectName(userId, contentType);
    }

    @Override
    public boolean isTmpKey(String objectName) {
        return objectName != null && objectName.startsWith(TMP_PREFIX + prefix());
    }

    @Override
    public boolean isTmpOwnedBy(String objectName, Long userId) {
        return objectName != null && userId != null
                && objectName.startsWith(TMP_PREFIX + prefix() + userId + "/");
    }

    @Override
    public String toFinalObjectName(String tmpObjectName) {
        if (!isTmpKey(tmpObjectName)) {
            throw new BusinessException(UploadApiStatus.FILE_PATH_INVALID);
        }
        return tmpObjectName.substring(TMP_PREFIX.length());
    }

    @Override
    public boolean isOwnedBy(String objectName, Long userId) {
        return objectName != null && userId != null
                && objectName.startsWith(prefix() + userId + "/");
    }

    /**
     * 归一化前缀：空值回退到调用方给的默认值，并保证以 / 结尾
     */
    protected static String normalizePrefix(String prefix, String fallback) {
        if (!StringUtils.hasText(prefix)) {
            return fallback;
        }
        return prefix.endsWith("/") ? prefix : prefix + "/";
    }

    /**
     * 32 位无连字符 UUID，作为对象名
     */
    protected static String newObjectId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 取归一化类型的扩展名，不存在时抛 {@code INVALID_FILE_TYPE}
     */
    protected String extensionOf(String contentType) {
        String extension = extensions().get(contentType);
        if (extension == null) {
            throw new BusinessException(UploadApiStatus.INVALID_FILE_TYPE);
        }
        return extension;
    }
}
