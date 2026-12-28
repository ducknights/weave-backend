package com.weave.user.auth.controller;

import com.weave.user.auth.model.dto.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.weave.model.model.ApiResult;
import com.weave.user.auth.model.enums.AuthApiStatus;
import com.weave.user.auth.service.AuthService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.weave.model.constant.Header;

import java.time.Duration;
import java.util.Optional;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    private static final String REFRESH_PATH = "/refresh";
    private static final Duration REFRESH_TOKEN_EXPIRE = Duration.ofDays(7);

    /**
     * 登录
     */
    @PostMapping("/login")
    public ResponseEntity<ApiResult<LoginResDto>> login(@Valid @NotNull @RequestBody ApiRequestDto apiRequestDto) {
        LoginResult loginResult = authService.login(apiRequestDto);
        ResponseCookie cookie = ResponseCookie.from(Header.REFRESH_TOKEN, loginResult.refreshToken())
                .httpOnly(true)
                .path(REFRESH_PATH)
                .maxAge(REFRESH_TOKEN_EXPIRE)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(AuthApiStatus.LOGIN_SUCCESS.response(loginResult.loginResDto()));
    }

    /**
     * 发送验证码
     */
    @PostMapping("/register/step1")
    public ResponseEntity<ApiResult<Void>> sendCode(@Valid @NotNull @RequestBody ApiRequestDto apiRequestDto) {
        authService.sendCode(apiRequestDto);
        return ResponseEntity.ok()
                .body(AuthApiStatus.CODE_SEND_SUCCESS.response());
    }

    /**
     * 验证验证码
     */
    @PostMapping("/register/step2")
    public ResponseEntity<ApiResult<Void>> verify(@Valid @NotNull @RequestBody VerifyCodeDto dto) {
        log.info("verify: {}", dto);
        authService.verifyCode(dto);
        return ResponseEntity.status(201)
                .body(AuthApiStatus.REGISTER_SUCCESS.response());
    }

    /**
     * 重置密码 —— 发送重置密码邮件
     */
    @PostMapping("/reset/step1")
    public ResponseEntity<ApiResult<Void>> resetPasswordStep1(@RequestParam String email) {
        authService.sendResetPasswordEmail(email);
        return ResponseEntity.ok()
                .body(AuthApiStatus.RESET_EMAIL_SENT.response());
    }

    /**
     * 重置密码 —— 携带重置令牌设置新密码
     */
    @PostMapping("/reset/step2")
    public ResponseEntity<ApiResult<Void>> resetPasswordStep2(
            @RequestHeader(value = Header.RESET_PASSWORD) String resetPasswordToken,
            @Valid @NotNull @RequestBody ResetPasswordDto dto) {
        authService.resetPassword(resetPasswordToken, dto);
        return ResponseEntity.ok()
                .body(AuthApiStatus.PASSWORD_RESET_SUCCESS.response());
    }

    /**
     * 登出
     */
    @PostMapping("/logout")
    public ResponseEntity<ApiResult<Void>> logout(@CookieValue(value = Header.REFRESH_TOKEN) String refreshToken) {
        authService.logout(refreshToken);
        // 清除刷新令牌
        ResponseCookie cookie = ResponseCookie.from(Header.REFRESH_TOKEN, "")
                .httpOnly(true)
                .path(REFRESH_PATH)
                .maxAge(0L)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(AuthApiStatus.LOGOUT_SUCCESS.response());
    }

    /**
     * 刷新令牌
     */
    @GetMapping("/refresh")
    public ResponseEntity<ApiResult<TokenDto>> getNewRefreshToken(@CookieValue(value = Header.REFRESH_TOKEN) String refreshToken) {
        // 刷新访问令牌
        TokenDto dto = authService.getNewAccessToken(refreshToken);
        // 刷新refresh token
        Optional<String> newRefreshToken = authService.getNewRefreshToken(refreshToken);
        // 根据有无新刷新令牌，决定是否添加cookie
        return newRefreshToken.map(token -> {
            ResponseCookie cookie = ResponseCookie.from(Header.REFRESH_TOKEN, token)
                    .httpOnly(true)
                    .path(REFRESH_PATH)
                    .maxAge(REFRESH_TOKEN_EXPIRE)
                    .build();
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, cookie.toString())
                    .body(AuthApiStatus.NEW_TOKEN_SUCCESS.response(dto));
        }).orElseGet(() -> ResponseEntity.ok()
                .body(AuthApiStatus.NEW_TOKEN_SUCCESS.response(dto)));
    }
}
