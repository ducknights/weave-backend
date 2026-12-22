package com.weave.post.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.weave.post.model.enums.PostStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("post")
public class Post {
    @TableId(type = IdType.ASSIGN_ID)
    private Long postId;    //postID
    private Long userId;  // 用户id
    private Long clubId;  // 社团id
    private String title;   // 标题
    private String content; // 内容
    private PostStatus status;  // 统一状态：草稿/审核/公开/隐藏/删除
    /** 驳回后重新编辑时业务上会把它置空；MyBatis-Plus 默认忽略 null 字段，这里必须强制写回 null */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String reviewRemark; // 审核备注（驳回原因等）
    private Long reviewerId;     // 审核人ID
    private LocalDateTime publishedTime; // 审核通过、变为公开的时间；“最新”列表按它排序
    private Integer viewCount;  // 浏览次数
    private Integer likeCount;  // 点赞次数
    private Integer collectCount;  // 收藏次数
    private Integer commentCount;  // 评论次数
    private LocalDateTime createdTime;  // 创建时间
    private LocalDateTime updatedTime;  // 更新时间
    @TableField(exist = false)
    private List<String> resources; // 资源列表

    // 构建空对象
    public static Post buildEmpty (Long postId) {
        return Post.builder().postId(postId).build();
    }
}
