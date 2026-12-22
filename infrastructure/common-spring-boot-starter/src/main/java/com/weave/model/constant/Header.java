package com.weave.model.constant;

public class Header {
    // 认证请求头
    public static final String AUTHORIZATION = "Authorization";
    // 认证请求头值
    public static final String BEARER = "Bearer ";
    // 刷新令牌请求头
    public static final String REFRESH_TOKEN = "Refresh-Token";
    // 重置密码请求头
    public static final String RESET_PASSWORD = "Reset-Password";
    // 签名请求头
    public static final String X_SIGNATURE = "X-Signature";
    // 签名时间戳请求头（毫秒）
    public static final String X_SIGN_TIMESTAMP = "X-Sign-Timestamp";
    // 用户ID请求头
    public static final String X_USER_ID = "X-User-Id";
    // 用户角色请求头
    public static final String X_USER_ROLES = "X-User-Roles";
    // 用户权限请求头
    public static final String X_USER_AUTHORITIES = "X-User-Authorities";
    // Content-Type请求头
    public static final String CONTENT_TYPE = "Content-Type";
    // 服务间内部调用密钥请求头（upload-service 的 /internal/** 接口校验）
    public static final String X_INTERNAL_SECRET = "X-Internal-Secret";
}
