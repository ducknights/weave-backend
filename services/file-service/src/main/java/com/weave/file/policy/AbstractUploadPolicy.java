package com.weave.file.policy;

import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 上传策略的公共骨架：MIME 归一化、扩展名映射、类型/大小校验、临时 Key 生成。
 */
public abstract class AbstractUploadPolicy implements UploadPolicy {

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
    public String buildTmpObjectName(Long userId, String contentType) {
        return ObjectKeys.tmp(userId, newObjectId(), extensionOf(contentType));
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
