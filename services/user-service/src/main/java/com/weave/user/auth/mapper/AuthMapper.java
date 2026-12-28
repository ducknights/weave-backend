package com.weave.user.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.weave.user.auth.model.dto.CustomUserDetails;
import com.weave.user.auth.model.dto.UserAuthDto;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AuthMapper extends BaseMapper<UserAuthDto> {

    @Select("SELECT id,email,password FROM users WHERE email = #{email}")
    // 根据邮箱查询用户信息
    UserAuthDto selectUserByEmail(String email);

    @Insert("INSERT INTO user_roles(user_id,role_id) VALUES(#{id},2)")
    // 默认角色为普通用户
    void insertUserRole(Long id);

    @Update("UPDATE users SET name = #{name} WHERE id = #{id}")
    int updateDisplayName(@Param("id") Long id, @Param("name") String name);

    CustomUserDetails selectUserDetailsByEmail(String email);

    @Select("SELECT id FROM users WHERE email = #{email}")
    Long selectUserIdByEmail(String email);
}
