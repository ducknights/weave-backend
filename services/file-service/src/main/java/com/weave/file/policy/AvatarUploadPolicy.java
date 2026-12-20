package com.weave.file.policy;

import com.weave.model.model.dto.file.UploadPurpose;
import com.weave.file.config.AvatarUploadProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * 头像的类型/大小与有效期策略；只支持单次 PUT。
 * <p>
 * Key 布局与其他用途一致（{@code {userId}/{uuid}.{ext}}，临时加 {@code tmp/}），
 * 头像不再单独占用 {@code avatar/} 前缀。
 */
@Component
@RequiredArgsConstructor
public class AvatarUploadPolicy extends AbstractUploadPolicy {

    private static final int DEFAULT_EXPIRY_SECONDS = 300;

    private static final int MAX_EXPIRY_SECONDS = 7 * 24 * 60 * 60;

    private static final Map<String, String> EXTENSIONS = Map.of(
            "image/jpeg", "jpg",
            "image/png", "png",
            "image/webp", "webp",
            "image/gif", "gif"
    );

    private final AvatarUploadProperties properties;

    @Override
    public UploadPurpose purpose() {
        return UploadPurpose.AVATAR;
    }

    @Override
    public boolean enabled() {
        return properties.isEnabled();
    }

    @Override
    public boolean supportsMultipart() {
        return false;
    }

    @Override
    public int presignExpirySeconds() {
        Duration expiry = properties.getPresignExpiry();
        if (expiry == null) {
            return DEFAULT_EXPIRY_SECONDS;
        }
        long seconds = expiry.toSeconds();
        if (seconds < 1) {
            return DEFAULT_EXPIRY_SECONDS;
        }
        return (int) Math.min(seconds, MAX_EXPIRY_SECONDS);
    }

    @Override
    protected Map<String, String> extensions() {
        return EXTENSIONS;
    }

    @Override
    protected Set<String> allowedTypes() {
        return properties.getAllowedTypes() == null ? Set.of() : properties.getAllowedTypes();
    }

    @Override
    protected long maxBytesFor(String contentType) {
        return properties.getMaxSize().toBytes();
    }
}
