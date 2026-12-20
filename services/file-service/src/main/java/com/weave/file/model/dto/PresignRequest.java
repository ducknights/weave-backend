package com.weave.file.model.dto;

import com.weave.model.model.dto.file.UploadPurpose;

import java.util.List;

/**
 * 公开签发接口的入参（前端经网关调用）。
 * <p>
 * 只接受"要传什么"，不接受对象 Key：Key 一律由服务端生成，
 * 客户端指定 Key 会破坏"tmp/ 下由生命周期兜底"的前提。
 *
 * @param purpose 上传用途；缺省按草稿处理
 * @param files   文件描述列表
 */
public record PresignRequest(UploadPurpose purpose, List<PresignFile> files) {

    /**
     * 单个文件的描述；size 仅用于前端预检提示，不作为可信依据
     */
    public record PresignFile(String contentType, Long size) {
    }
}
