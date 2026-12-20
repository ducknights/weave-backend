package com.weave.file.policy;

import com.weave.model.model.dto.file.UploadPurpose;

/**
 * 上传策略：一个「用途」对应一套允许类型与大小上限。
 * <p>
 * 对象 Key 不区分业务用途，统一是 {@code {userId}/{uuid}.{ext}}，
 * 直传阶段再加一层 {@code tmp/} 前缀。用途只影响「允许传什么」，
 * 以及由哪个业务服务在确认时把对象转正——对象存储里不需要人可读的 res/、avatar/ 分层。
 * <p>
 * 这是整个上传服务唯一的策略出口——签发侧只有这一份真相。
 * 业务服务保存时的校验是独立的兜底，刻意不回落成「每次都问上传服务」，
 * 以免把一次批量校验变成 N 次 RPC。
 */
public interface UploadPolicy {

    /**
     * 该策略负责的用途
     */
    UploadPurpose purpose();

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
     * 生成对象 Key；类型不在白名单时抛 {@code INVALID_FILE_TYPE}
     */
    String buildObjectName(Long userId, String contentType);

    /**
     * 生成**临时**对象 Key：{@code tmp/} + 正式 Key。
     * <p>
     * 直传先写临时前缀，业务确认时再由服务端"转正"（copy 到正式 Key）。
     * 未转正的对象由桶生命周期兜底清理，不需要在签发时写任何登记表。
     */
    String buildTmpObjectName(Long userId, String contentType);

    /**
     * 是否为临时 Key（{@code tmp/...}）
     */
    boolean isTmpKey(String objectName);

    /**
     * 临时 Key 是否属于指定用户（{@code tmp/{userId}/...}）
     */
    boolean isTmpOwnedBy(String objectName, Long userId);

    /**
     * 把临时 Key 映射为正式 Key：去掉开头的 {@code tmp/}。
     * <p>
     * 映射是确定性的，因此"转正"天然幂等：重复确认只会得到同一个正式 Key。
     */
    String toFinalObjectName(String tmpObjectName);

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

    /**
     * 是否是属于指定用户的正式 Key（{@code {userId}/...}，不含 tmp/）
     */
    boolean isOwnedBy(String objectName, Long userId);
}
