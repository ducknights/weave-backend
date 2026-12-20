package com.weave.post.service.impl;

import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.model.dto.file.FilePromoteRequest;
import com.weave.post.exception.BusinessException;
import com.weave.post.feign.UploadFeignClient;
import com.weave.post.model.enums.DraftApiStatus;
import com.weave.post.service.DraftResourceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 草稿资源确认实现：{@code tmp/{userId}/{uuid}.{ext}} → {@code {userId}/{uuid}.{ext}}。
 * <p>
 * 只做两件事：调 file-service 转正、保证 Key 属于当前用户。
 * 类型/大小/存在性全部由签发侧保证，内容服务不再重复校验，也不持有任何上传配置。
 * <p>
 * 孤儿责任：没保存的对象停在 {@code tmp/}，由桶生命周期清理；转正后落库失败会留下一个
 * 正式 Key 的孤儿对象——没有存量数据、也没有对账表，接受这个极小窗口。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DraftResourceServiceImpl implements DraftResourceService {

    private static final String TMP_PREFIX = "tmp/";

    private final UploadFeignClient uploadFeignClient;

    @Override
    public List<String> resolve(Long userId, List<String> objectNames) {
        List<String> keys = normalize(objectNames);
        if (keys.isEmpty()) {
            return List.of();
        }
        if (userId == null) {
            throw new BusinessException(DraftApiStatus.UNAUTHORIZED);
        }

        List<String> tmpKeys = new ArrayList<>();
        for (String key : keys) {
            requireUnderUser(key, userId);
            if (isTmp(key)) {
                tmpKeys.add(key);
            }
        }

        Map<String, String> promoted = tmpKeys.isEmpty() ? Map.of() : promote(userId, tmpKeys);

        List<String> result = new ArrayList<>(keys.size());
        for (String key : keys) {
            result.add(isTmp(key) ? promoted.get(key) : key);
        }
        return result;
    }

    /**
     * 调 file-service 转正；任何一项失败都让本次保存失败（宁可让用户重传，也不写半个引用）。
     */
    private Map<String, String> promote(Long userId, List<String> tmpKeys) {
        List<FilePromoteItem> items;
        try {
            items = uploadFeignClient.promote(new FilePromoteRequest(userId, tmpKeys));
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("调用 file-service 转正失败: userId={}, keys={}", userId, tmpKeys, e);
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }
        if (items == null || items.size() != tmpKeys.size()) {
            log.error("file-service 转正返回数量不匹配: 期望={}, 实际={}",
                    tmpKeys.size(), items == null ? 0 : items.size());
            throw new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        }
        Map<String, String> mapping = new LinkedHashMap<>(items.size());
        for (FilePromoteItem item : items) {
            if (!item.succeeded()) {
                log.warn("转正失败: tmp={}, code={}, error={}",
                        item.tmpObjectName(), item.code(), item.error());
                throw mapPromoteFailure(item);
            }
            mapping.put(item.tmpObjectName(), item.objectName());
        }
        return mapping;
    }

    /**
     * 把 file-service 的失败码映射成内容服务的错误码（对前端语义保持一致）
     */
    private BusinessException mapPromoteFailure(FilePromoteItem item) {
        return switch (item.code()) {
            case 404 -> new BusinessException(DraftApiStatus.FILE_NOT_FOUND);
            case 403 -> new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
            case 400 -> new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
            default -> new BusinessException(DraftApiStatus.UPLOAD_SERVICE_UNAVAILABLE);
        };
    }

    /**
     * Key 必须落在当前用户自己的命名空间下（{@code tmp/{userId}/...} 或 {@code {userId}/...}）
     */
    private void requireUnderUser(String key, Long userId) {
        if (key.contains("..")) {
            throw new BusinessException(DraftApiStatus.FILE_PATH_INVALID);
        }
        String expected = isTmp(key) ? TMP_PREFIX + userId + "/" : userId + "/";
        if (!key.startsWith(expected)) {
            throw new BusinessException(DraftApiStatus.FILE_ACCESS_DENIED);
        }
    }

    private boolean isTmp(String objectName) {
        return objectName.startsWith(TMP_PREFIX);
    }

    private List<String> normalize(List<String> objectNames) {
        if (CollectionUtils.isEmpty(objectNames)) {
            return List.of();
        }
        return objectNames.stream()
                .filter(StringUtils::hasText)
                .toList();
    }
}