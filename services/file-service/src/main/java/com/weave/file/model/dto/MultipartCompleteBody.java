package com.weave.file.model.dto;

import java.util.List;

/**
 * 提交分片清单的入参；objectName 必须是本用户 {@code tmp/} 下的对象。
 */
public record MultipartCompleteBody(String objectName, String uploadId, List<CompletedPart> parts) {

    public record CompletedPart(int partNumber, String etag) {
    }
}
