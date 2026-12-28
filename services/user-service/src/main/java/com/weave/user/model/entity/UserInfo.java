package com.weave.user.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.weave.user.model.eunms.GenderEnum;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 用户信息实体类
 */
@Data
@Builder
@TableName("users")
public class UserInfo {
    @TableId(type = IdType.AUTO)
    private Long id;
    @Size(min = 1, max = 15)
    private String name;
    private String avatar;
    @Email
    private String email;
    private GenderEnum gender;
    private LocalDate birthday;
    private String address;
    private String motto;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
