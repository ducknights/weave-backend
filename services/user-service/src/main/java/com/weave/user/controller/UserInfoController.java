package com.weave.user.controller;

import com.weave.user.model.dto.AvatarConfirmDto;
import com.weave.user.model.vo.UserInfoVo;
import com.weave.user.service.UserInfoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.model.model.ApiResult;
import com.weave.user.model.dto.UpdateUserInfoDto;
import com.weave.user.model.eunms.UserApiStatus;
import com.weave.security.util.SecurityUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Set;

@Log4j2
@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class UserInfoController {

    private final UserInfoService userInfoService;

    /**
     * 根据ID获取用户信息的接口方法
     *
     * @param id 用户ID，通过路径变量传递
     * @return UserInfo 返回用户信息对象
     */
    @GetMapping("/{id}/info")
    public UserBriefDto getUserById(@PathVariable Long id) {
        log.info("收到请求{}",id);
        return userInfoService.getUserBriefDtoById(id);
    }

    /**
     * 根据ID获取用户详细信息的接口方法
     *
     * @param id 用户ID，通过路径变量传递
     * @return UserInfoDto 返回用户详细信息对象
     */
    @GetMapping("/{id}/detail")
    public ResponseEntity<ApiResult<UserInfoVo>> getUserDetailById(@PathVariable Long id) {
        UserInfoVo vo = userInfoService.getUserInfoDtoById(id);
        return ResponseEntity.ok().body(UserApiStatus.SUCCESS.response(vo));
    }

    /**
     * 根据用户ID批量获取用户信息
     *
     * @param ids 用户ID集合
     * @return 返回一个Map，键为用户ID，值为对应的用户信息对象
     */
    @PostMapping("/info/batch")
    public Map<Long, UserBriefDto> getUserInfosByIds(@RequestBody Set<Long> ids) {
        return userInfoService.getUserInfosByIds(ids);
    }

    /**
     * 更新用户信息
     */
    @PutMapping("/info")
    public UpdateUserInfoDto updateUser(@RequestBody UpdateUserInfoDto user) {
        Long userId = SecurityUtils.getCurrentUserId();
        user.setId(userId);
        return userInfoService.updateUser(user);
    }

    /**
     * 确认头像已上传，校验通过后更新用户头像
     */
    @PostMapping("/avatar/confirm")
    public ResponseEntity<ApiResult<String>> confirmAvatar(@RequestBody AvatarConfirmDto dto) {
        Long userId = SecurityUtils.getCurrentUserId();
        String path = userInfoService.resolve(userId, dto == null ? null : dto.getObjectName());
        return ResponseEntity.ok(UserApiStatus.UPDATE_SUCCESS.response(path));
    }
}
