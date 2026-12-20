package com.weave.post.model.vo;

/**
 * 对象存储中已存在文件的元信息。
 */
public record FileObjectInfo(
        String objectName,
        long size,
        String contentType) {
}
