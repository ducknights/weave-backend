package com.weave.file.model.dto;

import java.util.List;

/**
 * 批量申请分片 URL 的入参。
 */
public record MultipartPartsBody(String objectName, String uploadId, List<Integer> partNumbers) {
}
