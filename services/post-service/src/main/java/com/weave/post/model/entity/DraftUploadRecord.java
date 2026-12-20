package com.weave.post.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 直传文件登记表。
 * <p>
 * 用途：记录通过预签名 URL 上传的文件。草稿保存时把记录标记为 REFERENCED；
 * 长期停留在 PENDING 的记录由定时任务清理，避免用户上传后放弃产生的孤儿文件。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("draft_upload_record")
public class DraftUploadRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 上传用户 ID
     */
    private Long userId;

    /**
     * 对象 Key
     */
    private String objectName;

    /**
     * 文件大小（字节）
     */
    private Long fileSize;

    /**
     * 文件 MIME 类型
     */
    private String contentType;

    /**
     * 状态：PENDING / REFERENCED
     */
    private String status;

    private LocalDateTime createdTime;

    private LocalDateTime updatedTime;
}
