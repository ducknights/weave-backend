package com.weave.file.policy;

import com.weave.model.model.dto.file.UploadPurpose;
import com.weave.file.config.DirectUploadProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 草稿资源的类型/大小与有效期策略。
 * <p>
 * Key 布局由公共骨架统一决定（{@code {userId}/{uuid}.{ext}}，临时加 {@code tmp/}），
 * 与内容服务的验收规则共享同一个契约：先按 {@code tmp/{userId}/} 判归属，转正后去掉 {@code tmp/}。
 */
@Component
@RequiredArgsConstructor
public class DraftUploadPolicy extends AbstractUploadPolicy {

    private static final int MAX_EXPIRY_SECONDS = 7 * 24 * 60 * 60;

    /**
     * 允许的类型 → 扩展名。覆盖草稿支持的图片与视频类型，
     * 避免出现「类型校验通过但推导不出扩展名」的坑（旧实现 webp/gif 就是这样被拒的）。
     */
    private static final Map<String, String> EXTENSIONS = Map.ofEntries(
            Map.entry("image/jpeg", "jpg"),
            Map.entry("image/png", "png"),
            Map.entry("image/webp", "webp"),
            Map.entry("image/gif", "gif"),
            Map.entry("video/mp4", "mp4"),
            Map.entry("video/webm", "webm"),
            Map.entry("video/quicktime", "mov")
    );

    private final DirectUploadProperties properties;

    @Override
    public UploadPurpose purpose() {
        return UploadPurpose.DRAFT;
    }

    @Override
    public boolean enabled() {
        return properties.isEnabled();
    }

    @Override
    public boolean supportsMultipart() {
        return true;
    }

    @Override
    public int presignExpirySeconds() {
        Duration expiry = properties.getPresignExpiry();
        long seconds = expiry == null ? 600 : expiry.toSeconds();
        if (seconds < 1) {
            seconds = 600;
        }
        return (int) Math.min(seconds, MAX_EXPIRY_SECONDS);
    }

    @Override
    protected Map<String, String> extensions() {
        return EXTENSIONS;
    }

    @Override
    protected Set<String> allowedTypes() {
        Set<String> allowed = new HashSet<>();
        if (properties.getAllowedImageTypes() != null) {
            allowed.addAll(properties.getAllowedImageTypes());
        }
        if (properties.getAllowedVideoTypes() != null) {
            allowed.addAll(properties.getAllowedVideoTypes());
        }
        return allowed;
    }

    @Override
    protected long maxBytesFor(String contentType) {
        boolean video = properties.getAllowedVideoTypes() != null
                && properties.getAllowedVideoTypes().contains(contentType);
        return video
                ? properties.getMaxVideoSize().toBytes()
                : properties.getMaxImageSize().toBytes();
    }
}
