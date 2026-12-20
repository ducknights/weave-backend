package com.weave.file.service;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;

import java.util.List;

/**
 * 转正服务：把 {@code tmp/} 下的临时对象搬到正式前缀。
 */
public interface FilePromoteService {

    /**
     * 批量转正，逐项返回结果（单项失败不影响其它项）。
     */
    List<FilePromoteItem> promote(FilePromoteRequest request);
}
