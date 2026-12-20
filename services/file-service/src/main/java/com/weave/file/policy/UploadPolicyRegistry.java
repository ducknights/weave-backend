package com.weave.file.policy;

import com.weave.model.model.dto.file.UploadPurpose;
import com.weave.file.exception.BusinessException;
import com.weave.file.model.enums.UploadApiStatus;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 按用途选择上传策略。
 */
@Component
public class UploadPolicyRegistry {

    private final Map<UploadPurpose, UploadPolicy> policies = new EnumMap<>(UploadPurpose.class);

    public UploadPolicyRegistry(List<UploadPolicy> policyList) {
        for (UploadPolicy policy : policyList) {
            policies.put(policy.purpose(), policy);
        }
    }

    /**
     * 取策略；用途为 null 时默认按草稿处理
     */
    public UploadPolicy get(UploadPurpose purpose) {
        UploadPurpose target = purpose == null ? UploadPurpose.DRAFT : purpose;
        UploadPolicy policy = policies.get(target);
        if (policy == null) {
            throw new BusinessException(UploadApiStatus.INVALID_PARAM);
        }
        return policy;
    }

}
