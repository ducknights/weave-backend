package com.weave.post.exception;

import com.weave.exception.AbstractBusinessException;
import com.weave.model.model.ApiStatus;
import com.weave.post.model.enums.PostApiStatus;

public class BusinessException extends AbstractBusinessException {

    public BusinessException(PostApiStatus status) {
        super(status);
    }

    /**
     * 上传/草稿接口沿用 DraftApiStatus 的错误码，统一用 ApiStatus 接收，避免维护两套同名异常类。
     */
    public BusinessException(ApiStatus status) {
        super(status);
    }
}
