package com.weave.file.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.Set;

/**
 * 草稿资源直传的**签发侧**配置。
 * <p>
 * 对应前缀：{@code weave.file.direct-upload}，只属于签发侧。
 * 内容服务的验收配置在 {@code weave.file.accept}（另一份，必须 ≤ 这里的上限）：
 * 各配一份是为了让保存草稿时不依赖跨服务调用，改配置必须两边同步。
 */
@Data
@Component
@ConfigurationProperties(prefix = "weave.file.direct-upload")
public class DirectUploadProperties {

    /**
     * 是否允许签发草稿资源上传 URL；关闭后 presign / 分片接口返回 503（回滚开关）
     */
    private boolean enabled = true;

    /**
     * 预签名 URL 有效期
     */
    private Duration presignExpiry = Duration.ofMinutes(10);

    /**
     * 单张图片大小上限
     */
    private DataSize maxImageSize = DataSize.ofMegabytes(10);

    /**
     * 单个视频大小上限
     */
    private DataSize maxVideoSize = DataSize.ofMegabytes(200);

    /**
     * 单次申请单文件 PUT URL 的数量上限
     */
    private int maxFilesPerBatch = 9;

    /**
     * 大文件走分片直传的阈值；小于该值走单次 PUT
     */
    private DataSize multipartThreshold = DataSize.ofMegabytes(16);

    /**
     * 分片大小；S3/MinIO 要求除最后一片外不小于 5MB，配置更小的值会被抬到 5MB
     */
    private DataSize partSize = DataSize.ofMegabytes(5);

    /**
     * 单次签发分片 URL 的数量上限（与前端批量申请的批大小保持一致）
     */
    private int maxPartsPerBatch = 9;

    /**
     * 单文件允许的最大分片数；超过时自动增大分片，硬上限受 S3 语义约束为 10000
     */
    private int maxParts = 1000;

    /**
     * 允许的图片 MIME 类型
     */
    private Set<String> allowedImageTypes = Set.of("image/jpeg", "image/png");

    /**
     * 允许的视频 MIME 类型
     */
    private Set<String> allowedVideoTypes = Set.of("video/mp4");
}
