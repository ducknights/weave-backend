package com.weave.post.model.enums;

import lombok.Getter;
import com.weave.model.model.ApiStatus;
import lombok.RequiredArgsConstructor;

/**
 * 草稿服务 API 状态枚举
 */
@Getter
@RequiredArgsConstructor
public enum DraftApiStatus implements ApiStatus {
    // 成功状态
    SUCCESS(200, "成功"),
    SAVE_DRAFT_SUCCESS(200, "草稿保存成功"),
    UPDATE_SUCCESS(200, "更新成功"),
    DELETE_SUCCESS(204, "删除成功"),
    SUBMIT_SUCCESS(200, "提交审核成功"),
    APPROVE_SUCCESS(200, "审核通过成功"),
    REJECT_SUCCESS(200, "审核驳回成功"),

    // 参数错误
    INVALID_PARAM(400, "参数无效"),
    EMPTY_TITLE(400, "草稿标题不能为空"),
    FILE_EMPTY(400, "文件为空"),
    INVALID_FILE_TYPE(400, "不支持的文件类型"),
    FILE_TOO_LARGE(400, "文件大小超出限制"),
    TOO_MANY_FILES(400, "单次上传文件数量超出限制"),
    FILE_PATH_INVALID(400, "文件路径无效"),
    MULTIPART_NOT_REQUIRED(400, "文件未达到分片阈值，请使用单次直传"),
    TOO_MANY_PARTS(400, "分片数量超出限制"),
    MULTIPART_SESSION_INVALID(400, "分片上传会话无效"),

    // 权限错误
    UNAUTHORIZED(401, "未授权"),
    PERMISSION_DENIED(403, "无权操作"),
    FILE_ACCESS_DENIED(403, "无权引用该文件"),

    // 资源不存在
    DRAFT_NOT_FOUND(404, "草稿不存在"),
    NO_PENDING_DRAFT(404, "当前没有可拉取的待审核帖子"),
    FILE_NOT_FOUND(404, "文件不存在或尚未上传完成"),

    // 业务逻辑错误
    DRAFT_ALREADY_EXISTS(409, "每个用户只能拥有一条草稿"),

    // 依赖服务
    UPLOAD_DISABLED(503, "上传功能已关闭"),
    UPLOAD_SERVICE_UNAVAILABLE(503, "上传服务暂不可用，请稍后重试"),

    // 系统错误
    SYSTEM_ERROR(500, "系统错误");

    private final int code;
    private final String msg;
}
