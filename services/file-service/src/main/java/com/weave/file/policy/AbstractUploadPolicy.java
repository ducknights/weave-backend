package com.weave.file.policy;

import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 上传策略的公共骨架：Key 生成、MIME 归一化、扩展名映射、归属判定。
 * <p>
 * Key 布局只有一种：正式 {@code {userId}/{uuid}.{ext}}、临时 {@code tmp/{userId}/{uuid}.{ext}}。
 * 用途不进入 Key —— 同一张桶里靠 userId 分段即可，转正就是去掉 {@code tmp/} 这一层。
 */
public abstract class AbstractUploadPolicy implements UploadPolicy {

    /**
     * 临时对象前缀；转正时只去掉这一层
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
    public String buildObjectName(Long userId, String contentType) {
        return userId + "/" + newObjectId() + "." + extensionOf(contentType);
    }

    @Override
    public String buildTmpObjectName(Long userId, String contentType) {
        return TMP_PREFIX + buildObjectName(userId, contentType);
    }

    @Override
    public boolean isTmpKey(String objectName) {
        return objectName != null && objectName.startsWith(TMP_PREFIX);
    }

    @Override
    public boolean isTmpOwnedBy(String objectName, Long userId) {
        return objectName != null && userId != null
                && objectName.startsWith(TMP_PREFIX + userId + "/");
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
                && !isTmpKey(objectName)
                && objectName.startsWith(userId + "/");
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
