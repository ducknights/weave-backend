package com.weave.file.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.Set;

/**
 * 头像直传的**签发侧**配置，对应前缀 {@code weave.file.avatar-upload}。
 * <p>
 * 头像体积小（默认 2MB 上限），只走单次 PUT，不支持分片。
 */
@Data
@Component
@ConfigurationProperties(prefix = "weave.file.avatar-upload")
public class AvatarUploadProperties {

    /**
     * 是否允许签发头像上传 URL；关闭后 presign 返回 503
     */
    private boolean enabled = true;

    /**
     * 预签名上传 URL 有效期
     */
    private Duration presignExpiry = Duration.ofMinutes(5);

    /**
     * 头像大小上限
     */
    private DataSize maxSize = DataSize.ofMegabytes(2);

    /**
     * 允许的头像 MIME 类型
     */
    private Set<String> allowedTypes = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
}
