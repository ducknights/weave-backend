package com.weave.file.model.enums;

import com.weave.model.model.ApiStatus;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 上传服务状态码。
 * <p>
 * 这些错误会以 {@code ApiResult} 返回给调用方（内容服务/用户服务），
 * 调用方按 code 映射成自己的业务错误码，因此这里的 code 必须与业务侧的语义对齐。
 */
@Getter
@RequiredArgsConstructor
public enum UploadApiStatus implements ApiStatus {

    SUCCESS(200, "成功"),

    // 参数错误
    INVALID_PARAM(400, "参数无效"),
    INVALID_FILE_TYPE(400, "不支持的文件类型"),
    FILE_EMPTY(400, "文件为空"),
    FILE_TOO_LARGE(400, "文件大小超出限制"),
    FILE_PATH_INVALID(400, "文件路径无效"),
    MULTIPART_NOT_REQUIRED(400, "文件未达到分片阈值，请使用单次直传"),
    TOO_MANY_PARTS(400, "分片数量超出限制"),
    MULTIPART_SESSION_INVALID(400, "分片上传会话无效"),
    MULTIPART_UNSUPPORTED(400, "该上传用途不支持分片"),

    // 权限
    UNAUTHORIZED(401, "未授权"),
    FILE_ACCESS_DENIED(403, "无权操作该文件"),

    // 资源
    FILE_NOT_FOUND(404, "文件不存在或尚未上传完成"),

    // 限流/开关
    QUOTA_EXCEEDED(429, "上传过于频繁，请稍后再试"),
    UPLOAD_DISABLED(503, "上传功能已关闭"),

    // 系统
    SYSTEM_ERROR(500, "系统错误");

    private final int code;
    private final String msg;
}
