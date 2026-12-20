package com.weave.post.service;

import com.weave.post.model.dto.MultipartAbortDto;
import com.weave.post.model.dto.MultipartCompleteDto;
import com.weave.post.model.dto.MultipartInitDto;
import com.weave.post.model.dto.MultipartPartsDto;
import com.weave.post.model.vo.MultipartInitVo;
import com.weave.post.model.vo.MultipartPartVo;

import java.util.List;

/**
 * 草稿资源分片直传服务。
 * <p>
 * 适用于超过单次 PUT 阈值（默认 16MB）的大文件，典型是视频。
 * 分片上传同样直传最终 Key，字节不经过业务服务。
 */
public interface DraftChunkedUploadService {

    /**
     * 初始化分片上传：生成对象 Key、创建 MinIO 分片会话并登记 PENDING。
     *
     * @return 对象 Key、uploadId、分片大小与分片总数
     */
    MultipartInitVo init(Long userId, MultipartInitDto dto);

    /**
     * 为一批分片签发上传 URL。
     */
    List<MultipartPartVo> signParts(Long userId, MultipartPartsDto dto);

    /**
     * 提交分片清单完成上传，并校验最终对象的大小与类型。
     *
     * @return 最终对象 Key
     */
    String complete(Long userId, MultipartCompleteDto dto);

    /**
     * 放弃分片上传，释放已上传的分片。
     */
    void abort(Long userId, MultipartAbortDto dto);
}