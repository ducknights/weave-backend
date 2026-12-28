package com.weave.file.service;

import com.weave.model.model.dto.file.FilePromoteItem;

import java.util.List;

/**
 * 转正服务：把 {@code tmp/} 下的临时对象搬到正式前缀。
 */
public interface FilePromoteService {

    /**
     * 批量确认并转正，逐项返回结果（单项失败不影响其它项）。
     * <p>
     * 调用者必须是已登录用户（例如自己名下的 {@code tmp/{userId}/...} 或
     * {@code {userId}/...}）。失败项以 code 表达（403/404/500）。
     */
    List<FilePromoteItem> promote(List<String> objectNames);
}
