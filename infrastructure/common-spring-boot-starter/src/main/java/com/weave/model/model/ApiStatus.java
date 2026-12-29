package com.weave.model.model;

/**
 * API 状态码接口 —— 各服务 ApiStatus 枚举的公共契约
 */
public interface ApiStatus {

    int getCode();

    String getMsg();

    default ApiResult<Void> response() {
        return response(null);
    }

    default <T> ApiResult<T> response(T data) {
        return new ApiResult<>(getCode(), getMsg(), data);
    }
}
