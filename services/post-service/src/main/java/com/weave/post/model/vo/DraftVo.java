package com.weave.post.model.vo;

import com.weave.post.model.enums.PostStatus;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 草稿详情 VO
 */
@Data
@Builder
public class DraftVo {
    // 草稿ID（即统一内容 ID；发布后与 postId 相同）
    private Long draftId;
    // 用户ID
    private Long userId;
    // 社区ID
    private Long clubId;
    // 标题
    private String title;
    // 内容
    private String content;
    // 统一内容状态（草稿/审核中/审核驳回）
    private PostStatus status;
    // 审核备注
    private String reviewRemark;
    // 发布的帖子ID（与 draftId 为同一个值，仅为兼容旧响应保留）
    private Long publishedPostId;
    // 资源列表
    private List<String> resources;
    // 创建时间
    private LocalDateTime createdTime;
    // 更新时间
    private LocalDateTime updatedTime;
}
