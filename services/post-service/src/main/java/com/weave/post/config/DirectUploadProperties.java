package com.weave.post.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.Set;

/**
 * 草稿直传的**验收侧**配置，对应前缀 {@code weave.file.direct-upload}。
 * <p>
 * 同一前缀下 file-service 绑定的是签发侧字段（presign-expiry、分片参数、类型白名单）；
 * 这里只保留保存草稿时需要的验收字段。每个字段都必须与 file-service 的对应项保持一致，
 * 且这里的上限不允许大于签发侧（否则会出现「签发通过但保存被拒」）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "weave.file.direct-upload")
public class DirectUploadProperties {

    /**
     * 对象 Key 前缀，与 file-service 一致：{prefix}{userId}/{yyyyMM}/{uuid}.{ext}
     */
    private String keyPrefix = "res/";

    /**
     * 单张图片大小上限
     */
    private DataSize maxImageSize = DataSize.ofMegabytes(10);

    /**
     * 单个视频大小上限
     */
    private DataSize maxVideoSize = DataSize.ofMegabytes(200);

    /**
     * 允许的图片 MIME 类型
     */
    private Set<String> allowedImageTypes = Set.of("image/jpeg", "image/png");

    /**
     * 允许的视频 MIME 类型
     */
    private Set<String> allowedVideoTypes = Set.of("video/mp4");

    /**
     * 上传后未被草稿引用的记录保留时长；超时后删除对象与记录
     */
    private Duration retention = Duration.ofDays(7);
}
