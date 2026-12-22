package com.weave.file.model.dto;

/**
 * 放弃分片上传的入参。
 */
public record MultipartAbortBody(String objectName, String uploadId) {
}
