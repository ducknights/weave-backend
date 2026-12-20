package com.weave.post.service;

import com.weave.post.model.vo.FileObjectInfo;
import com.weave.post.model.vo.PresignFileVo;

import java.util.List;
import java.util.Map;

/**
 * 草稿资源直传服务。
 */
public interface DraftUploadService {

    /**
     * 为一批文件生成上传预签名 URL，并登记为 PENDING。
     *
     * @param contentTypes 每个文件的 MIME 类型
     */
    List<PresignFileVo> presign(Long userId, List<String> contentTypes);

    /**
     * 校验草稿引用的直传对象：归属、存在性、大小、类型。
     *
     * @return 已校验对象的元信息
     */
    Map<String, FileObjectInfo> validateResources(Long userId, List<String> objectNames);

    /**
     * 把被草稿引用的对象标记为 REFERENCED。
     */
    void markReferenced(Long userId, List<String> objectNames, Map<String, FileObjectInfo> infos);

    /**
     * 把不再被草稿引用的对象退回 PENDING，交给清理任务处理。
     */
    void markUnreferenced(Long userId, List<String> objectNames);

    /**
     * 清理超过保留期仍未被引用的上传记录及其对象。
     *
     * @return 清理数量
     */
    int cleanupExpired();
}
