package com.weave.user.service;

/**
 * 头像直传确认服务。
 * <p>
 * 签发（presign）已下放到 file-service 的公开接口（{@code POST /api/file/presign}，
 * {@code purpose=AVATAR}）；本服务只负责确认：把 {@code tmp/} 对象转正、复核类型与大小、
 * 写入 {@code user_info.avatar} 并删除旧头像。
 */
public interface AvatarUploadService {

    /**
     * 确认头像已上传。
     *
     * @param objectName 前端上传后拿到的对象 Key（{@code tmp/{userId}/...} 或已转正的 {@code {userId}/...}）
     * @return 最终头像对象 Key
     */
    String confirm(Long userId, String objectName);
}
