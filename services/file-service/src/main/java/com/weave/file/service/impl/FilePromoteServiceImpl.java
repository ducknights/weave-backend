package com.weave.file.service.impl;

import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;
import com.weave.file.policy.ObjectKeys;
import com.weave.file.service.FilePromoteService;
import com.weave.minio.util.MinioUtil;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import io.minio.StatObjectResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 转正实现：{@code tmp/{userId}/{uuid}.{ext}} → {@code {userId}/{uuid}.{ext}}。
 * <p>
 * 关键约定：
 * <ul>
 *   <li><b>映射是确定性的</b>：正式 Key 就是临时 Key 去掉 {@code tmp/}，重复转正得到同一个 Key；</li>
 *   <li><b>幂等</b>：正式对象已存在即视为成功（上次转正成功但响应丢失 / 保存失败后重试）；</li>
 *   <li><b>先 copy 后删</b>：复制成功才删临时对象；删失败不影响正确性，交给桶生命周期兜底；</li>
 *   <li><b>不碰字节</b>：copy 是对象存储的服务端操作，大视频也不占应用内存与带宽。</li>
 * </ul>
 * 孤儿责任分界：转正前停在 {@code tmp/} 的对象由生命周期清理；
 * 转正后的对象由业务服务的引用记录兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FilePromoteServiceImpl implements FilePromoteService {

    private final MinioUtil minioUtil;

    @Override
    public List<FilePromoteItem> promote(FilePromoteRequest request) {
        if (request == null || request.userId() == null) {
            throw new BusinessException(UploadApiStatus.UNAUTHORIZED);
        }
        if (CollectionUtils.isEmpty(request.objectNames())) {
            return List.of();
        }
        List<FilePromoteItem> results = new ArrayList<>(request.objectNames().size());
        for (String tmpObjectName : request.objectNames()) {
            results.add(promoteOne(request.userId(), tmpObjectName));
        }
        return results;
    }

    private FilePromoteItem promoteOne(Long userId, String tmpObjectName) {
        if (tmpObjectName == null || tmpObjectName.isBlank() || tmpObjectName.contains("..")) {
            return failure(tmpObjectName, UploadApiStatus.FILE_PATH_INVALID);
        }
        if (!ObjectKeys.isTmp(tmpObjectName)) {
            return failure(tmpObjectName, UploadApiStatus.FILE_PATH_INVALID);
        }
        if (!ObjectKeys.isTmpOwnedBy(tmpObjectName, userId)) {
            return failure(tmpObjectName, UploadApiStatus.FILE_ACCESS_DENIED);
        }
        String finalObjectName = ObjectKeys.toFinal(tmpObjectName);

        try {
            // 1) 已经转正过：直接成功（幂等），顺手清掉可能残留的临时对象
            StatObjectResponse existingFinal = minioUtil.statObject(finalObjectName);
            if (existingFinal != null) {
                deleteTmpQuietly(tmpObjectName);
                log.info("对象已转正，跳过复制: tmp={}, final={}", tmpObjectName, finalObjectName);
                return FilePromoteItem.success(tmpObjectName, finalObjectName);
            }

            // 2) 临时对象必须存在：不存在说明用户没传成功或已被生命周期清理
            StatObjectResponse tmpStat = minioUtil.statObject(tmpObjectName);
            if (tmpStat == null) {
                log.warn("转正失败，临时对象不存在: tmp={}", tmpObjectName);
                return failure(tmpObjectName, UploadApiStatus.FILE_NOT_FOUND);
            }

            // 3) 先 copy 再删源；copy 抛异常时临时对象保持原样，重试仍可成功
            minioUtil.copyObject(tmpObjectName, finalObjectName);
            deleteTmpQuietly(tmpObjectName);
            log.info("对象转正完成: tmp={}, final={}, size={}",
                    tmpObjectName, finalObjectName, tmpStat.size());
            return FilePromoteItem.success(tmpObjectName, finalObjectName);
        } catch (RuntimeException e) {
            log.error("转正异常: tmp={}, final={}", tmpObjectName, finalObjectName, e);
            return failure(tmpObjectName, UploadApiStatus.SYSTEM_ERROR);
        }
    }

    private FilePromoteItem failure(String tmpObjectName, UploadApiStatus status) {
        return FilePromoteItem.failure(tmpObjectName, status.getCode(), status.getMsg());
    }

    /**
     * 删除临时对象是"尽力而为"：删不掉只会多占一份临时存储，桶生命周期会兜底
     */
    private void deleteTmpQuietly(String tmpObjectName) {
        try {
            minioUtil.deleteFile(tmpObjectName);
        } catch (RuntimeException e) {
            log.warn("删除临时对象失败（不影响转正结果）: {}", tmpObjectName, e);
        }
    }
}
