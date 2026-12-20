package com.weave.user.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.util.Set;

/**
 * 头像直传配置。
 * <p>
 * 对应配置前缀：{@code weave.file.avatar-upload}
 * <p>
 * 头像体积小（默认 2MB 上限），只走单次 PUT，不需要分片。
 */
@Data
@Component
@ConfigurationProperties(prefix = "weave.file.avatar-upload")
public class AvatarUploadProperties {

    /**
     * 是否启用头像直传；关闭后 presign 接口返回 503，前端回退到 multipart 中转接口
     */
    private boolean enabled = true;

    /**
     * 头像大小上限；前端裁切压缩后通常只有几十 KB
     */
    private DataSize maxSize = DataSize.ofMegabytes(2);

    /**
     * 对象 Key 前缀，最终格式：{prefix}{userId}/{uuid}.{ext}
     */
    private String keyPrefix = "avatar/";

    /**
     * 允许的头像 MIME 类型
     */
    private Set<String> allowedTypes = Set.of(
            "image/jpeg", "image/png", "image/webp", "image/gif");
}
