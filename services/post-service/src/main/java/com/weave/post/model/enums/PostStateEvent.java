package com.weave.post.model.enums;

/**
 * 内容（帖子）统一状态转换事件：草稿/审核/发布后的隐藏、恢复、删除共用同一套状态机。
 */
public enum PostStateEvent {
    /** 提交审核（DRAFT/REJECTED -> PENDING） */
    SUBMIT,

    /** 被驳回后重新编辑（REJECTED -> DRAFT） */
    REVISE,

    /** 审核通过并发布（PENDING -> PUBLIC） */
    APPROVE,

    /** 审核驳回（PENDING -> REJECTED） */
    REJECT,

    /** 隐藏帖子 */
    HIDE,

    /** 恢复帖子（取消隐藏） */
    RESTORE,

    /** 删除帖子 */
    DELETE
}
