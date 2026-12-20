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
 * 已转正对象的引用记录。
 * <p>
 * 直传链路改成「tmp/ 前缀 + 确认转正」后，签发阶段**不再写任何登记**：
 * 没转正的对象停在 {@code tmp/} 下，由桶生命周期清理。
 * <p>
 * 这张表只记录**已经转正到正式前缀**的对象：转正成功但业务落库失败（进程崩溃、
 * 事务回滚）会留下一条 PENDING，由清理任务在保留期后删除对象与记录，避免正式前缀
 * 堆积孤儿；业务落库成功时标记为 REFERENCED，不再被清理。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("file_object_record")
public class FileObjectRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 归属用户
     */
    private Long userId;

    /**
     * 上传用途：DRAFT / AVATAR
     */
    private String purpose;

    /**
     * 正式对象 Key（转正后的 Key，不是 tmp/ Key）
     */
    private String objectKey;

    /**
     * 文件大小（字节）
     */
    private Long fileSize;

    /**
     * 文件 MIME 类型
     */
    private String contentType;

    /**
     * 状态：PENDING（已转正、尚未被业务引用） / REFERENCED（已被引用）
     */
    private String status;

    private LocalDateTime createdTime;

    private LocalDateTime updatedTime;
}
