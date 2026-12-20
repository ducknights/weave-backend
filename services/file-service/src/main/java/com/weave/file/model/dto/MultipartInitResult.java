package com.weave.file.model.dto;

/**
 * 分片上传会话的初始化结果。
 *
 * @param objectName 临时对象 Key（{@code tmp/...}）
 * @param uploadId   对象存储返回的分片会话 ID
 * @param partSize   服务端确定的分片大小（前端必须按此切片）
 * @param partCount  分片总数
 * @param expiresIn  分片 URL 有效期（秒）
 */
public record MultipartInitResult(String objectName, String uploadId,
                                  long partSize, int partCount, int expiresIn) {
}
