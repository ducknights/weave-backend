package com.weave.file.service;

import com.weave.file.model.dto.MultipartCompleteBody;
import com.weave.file.model.dto.MultipartInitResult;
import com.weave.file.model.dto.MultipartPartVo;
import com.weave.file.model.dto.PresignItem;
import com.weave.file.policy.UploadPolicy;

import java.util.List;

/**
 * 上传签发服务：所有直传 URL 的唯一签发入口。
 */
public interface UploadSignService {

    /**
     * 为一批文件签发单次 PUT 直传 URL（对象落在 {@code tmp/} 下）
     *
     * @param policy 该用途的允许类型/大小/有效期策略
     */
    List<PresignItem> presign(Long userId, List<String> contentTypes, UploadPolicy policy);

    /**
     * 初始化分片上传会话（只有草稿资源支持分片）
     */
    MultipartInitResult initMultipart(Long userId, String contentType, long size);

    /**
     * 批量签发分片上传 URL
     */
    List<MultipartPartVo> signParts(Long userId, String objectName, String uploadId, List<Integer> partNumbers);

    /**
     * 提交分片清单，完成分片上传
     *
     * @return 临时对象 Key
     */
    String completeMultipart(Long userId, String objectName, String uploadId,
                             List<MultipartCompleteBody.CompletedPart> parts);

    /**
     * 放弃分片上传（幂等）
     */
    void abortMultipart(Long userId, String objectName, String uploadId);
}
