package com.weave.user.auth.model.enums;

import lombok.Getter;
import com.weave.model.model.ApiStatus;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum AuthApiStatus implements ApiStatus {
    LOGIN_SUCCESS(200,"登录成功"),
    LOGIN_FAILED(401,"登录失败，用户名或密码错误"),
    REGISTER_SUCCESS(200,"注册成功"),
    REGISTER_FAILED(409,"注册失败"),
    LOGOUT_SUCCESS(200,"登出成功"),
    CODE_SEND_SUCCESS(200,"验证码发送成功" ),
    CODE_SEND_FAILED(400, "验证码发送失败"),
    NEW_TOKEN_SUCCESS(200, "新令牌获取成功"),
    NEW_TOKEN_FAIL(401, "新令牌获取失败"),
    EMAIL_ALREADY_REGISTERED(409, "邮箱已注册"),
    CODE_ALREADY_SENT(400, "验证码已发送"),
    CODE_EXPIRED(400, "验证码已过期"),
    CODE_ERROR(400, "验证码错误"),
    LOGOUT_FAILED(401, "登出失败"),
    TOKEN_GENERATE_FAILED(500, "令牌生成失败"),
    SYSTEM_ERROR(500, "系统错误"),
    PASSWORD_RESET_SUCCESS(200, "密码重置成功"),
    RESET_TOKEN_INVALID(401, "重置令牌无效或已过期"),
    RESET_EMAIL_SENT(200, "重置密码邮件已发送");

    private final int code;
    private final String msg;
}
