package com.weave.file.policy;

/**
 * 上传策略：一种用途的允许类型、大小上限与预签名有效期。
 * <p>
 * 对象 Key 不在这里生成，统一由 {@link ObjectKeys} 决定；用途只影响「允许传什么」。
 * 每种用途有自己的公开签发入口，因此策略不需要再携带用途枚举。
 */
public interface UploadPolicy {

    /**
     * 预签名 URL 有效期（秒）
     */
    int presignExpirySeconds();

    /**
     * 该用途当前是否允许签发（头像有独立开关）
     */
    boolean enabled();

    /**
     * 该用途是否支持分片上传
     */
    boolean supportsMultipart();

    /**
     * 单次可申请 URL 的文件数上限
     */
    int maxFilesPerBatch();

    /**
     * 生成临时对象 Key；类型不在白名单时抛 {@code INVALID_FILE_TYPE}
     */
    String buildTmpObjectName(Long userId, String contentType);

    /**
     * 归一化 MIME：去空白、小写、去掉 {@code ;} 之后的参数
     */
    String normalizeContentType(String contentType);

    /**
     * 校验 MIME 类型是否在允许集合内（签发前只有类型，没有可信大小）
     */
    void validateType(String contentType);

    /**
     * 校验类型与大小（size 为客户端声明值，仅用于签发前预检）
     */
    void validateTypeAndSize(String contentType, long size);
}
