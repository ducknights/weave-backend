package com.weave.post.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 分片上传的初始化结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MultipartInitVo {

    /**
     * 最终对象 Key，保存草稿时放进 resourcesPath
     */
    private String objectName;

    /**
     * MinIO 的分片上传会话 ID，后续申请分片 URL 与提交分片都要带上
     */
    private String uploadId;

    /**
     * 前端切片的字节大小（由服务端确定，保证除最后一片外不小于 5MB）
     */
    private long partSize;

    /**
     * 分片总数
     */
    private int partCount;

    /**
     * 分片 URL 有效期（秒）
     */
    private long expiresIn;
}