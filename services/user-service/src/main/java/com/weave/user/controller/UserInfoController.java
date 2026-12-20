package com.weave.user.controller;

import com.weave.user.model.dto.AvatarConfirmDto;
import com.weave.user.model.vo.UserInfoVo;
import com.weave.user.service.AvatarUploadService;
import com.weave.user.service.UserInfoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import com.weave.model.model.dto.AuthUserDto;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.model.model.ApiResult;
import com.weave.user.model.dto.UpdateUserInfoDto;
import com.weave.user.model.entity.UserInfo;
import com.weave.user.model.eunms.UserApiStatus;
import com.weave.security.util.SecurityUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Log4j2
@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class UserInfoController {

    private final UserInfoService userInfoService;
    private final AvatarUploadService avatarUploadService;

    /**
     * 处理用户注册请求的接口方法
     *
     * @param user 包含用户注册信息的AuthUserDto对象，通过请求体传递
     * @return UserInfo 返回创建成功的用户信息对象
     */
    @PostMapping("/info")
    public UserInfo createUser(@RequestBody AuthUserDto user) {
        return userInfoService.createUser(user);
    }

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
     * 确认头像已上传，校验通过后更新用户头像。
     * <p>
     * 签发已下放到 file-service（{@code POST /api/file/presign}，{@code purpose=AVATAR}，
     * 返回 {@code tmp/avatar/...} Key）；本接口负责把临时对象转正、复核并写入头像。
     *
     * @param dto 上传完成后拿到的对象 Key（tmp/ 或已转正的 avatar/ 前缀）
     * @return 最终头像路径
     */
    @PostMapping("/avatar/confirm")
    public ResponseEntity<ApiResult<String>> confirmAvatar(@RequestBody AvatarConfirmDto dto) {
        Long userId = SecurityUtils.getCurrentUserId();
        String path = avatarUploadService.confirm(userId, dto == null ? null : dto.getObjectName());
        return ResponseEntity.ok(UserApiStatus.UPDATE_SUCCESS.response(path));
    }

    /**
     * 头像读 URL 已迁移到 file-service：{@code GET /api/file/url?key=avatar/...}
     * 这里只保留 confirm 之后的写入逻辑。
     */

    @GetMapping("/health")
    public ResponseEntity<String> healthCheck() {
        return ResponseEntity.ok().body("服务运行正常");
    }
}
