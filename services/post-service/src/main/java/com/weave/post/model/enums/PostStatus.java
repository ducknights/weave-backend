package com.weave.post.model.enums;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 内容（帖子）统一状态。
 * <p>
 * 草稿、审核中、驳回、公开、隐藏、删除都是同一个 {@code Post} 聚合的状态：
 * 保存草稿时就生成 postId，审核通过只是同一行从 PENDING 变成 PUBLIC，不再新建一行帖子。
 * <p>
 * {@code @EnumValue} 写库用 code：PUBLIC/HIDDEN/DELETED 保持历史值 1/2/3，草稿态用 4/5/6，
 * 这样已有 post.status 数据不需要改写。
 */
@Getter
public enum PostStatus {
    DRAFT(4, "草稿"),
    PENDING(5, "审核中"),
    REJECTED(6, "审核驳回"),
    PUBLIC(1, "公开"),
    HIDDEN(2, "隐藏"),
    DELETED(3, "删除");

    @EnumValue
    private final int code;
    @JsonValue
    private final String desc;

    PostStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}
