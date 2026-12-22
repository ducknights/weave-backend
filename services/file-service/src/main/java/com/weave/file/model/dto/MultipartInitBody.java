package com.weave.file.model.dto;

/**
 * 分片初始化入参：客户端声明类型与大小，服务端按策略校验并决定分片大小。
 */
public record MultipartInitBody(String contentType, Long size) {
}
