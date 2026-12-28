package com.weave.user.auth.model.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ResetPasswordDto {
    private String email;
    private String code;
    @NotBlank(message = "新密码不能为空")
    private String password;
}
