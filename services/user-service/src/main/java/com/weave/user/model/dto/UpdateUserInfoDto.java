package com.weave.user.model.dto;

import com.weave.user.model.eunms.GenderEnum;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;

@Data
@Builder
public class UpdateUserInfoDto {
    /**
     * 用户ID
     */
    private Long id;
    /**
     * 用户名
     */
    @Size(min = 1, max = 15)
    private String name;
    /**
     * 头像
     */
    private String avatar;
    /**
     * 性别
     */
    private GenderEnum gender;
    /**
     * 生日
     */
    private LocalDate birthday;
    /**
     * 地址
     */
    private String address;
    /**
     * 签名
     */
    private String motto;
}
