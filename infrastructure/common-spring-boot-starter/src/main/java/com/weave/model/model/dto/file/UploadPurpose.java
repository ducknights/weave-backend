package com.weave.model.model.dto.file;

/**
 * 上传用途：决定对象 Key 布局、允许类型与大小上限。
 * <p>
 * 由 upload-service 按用途选择不同的策略实现，调用方只需声明"这次上传是干什么用的"。
 */
public enum UploadPurpose {

    /**
     * 草稿资源：图片 + 视频，可走分片。Key 统一为 {@code {userId}/{uuid}.{ext}}，直传阶段加 {@code tmp/}。
     */
    DRAFT,

    /**
     * 用户头像：仅图片，只走单次 PUT。Key 布局与草稿一致（{@code {userId}/{uuid}.{ext}}）。
     */
    AVATAR
}
