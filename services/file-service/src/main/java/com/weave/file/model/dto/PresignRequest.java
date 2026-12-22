package com.weave.file.model.dto;

import java.util.List;

/**
 * 公开签发接口的入参：只接受「要传什么」，不接受对象 Key。
 *
 * @param files 文件描述列表；size 仅用于前端预检提示，不作为可信依据
 */
public record PresignRequest(List<PresignFile> files) {

    /**
     * 单个文件的描述
     */
    public record PresignFile(String contentType, Long size) {
    }
}
