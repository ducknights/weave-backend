package com.weave.user.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.type.TypeReference;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.model.model.dto.file.FilePromoteItem;
import com.weave.model.util.CacheKeyUtil;
import com.weave.rabbitmq.util.MQUtil;
import com.weave.redis.annotation.RedisCacheable;
import com.weave.redis.constant.CacheKey;
import com.weave.redis.util.RedisUtil;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.ClubFeignClient;
import com.weave.user.feign.PostFeignClient;
import com.weave.user.feign.UploadFeignClient;
import com.weave.user.mapper.UserInfoMapper;
import com.weave.user.model.constant.CacheSpec;
import com.weave.user.model.dto.UpdateUserInfoDto;
import com.weave.user.model.entity.UserInfo;
import com.weave.user.model.eunms.UserApiStatus;
import com.weave.user.model.vo.UserInfoVo;
import com.weave.user.service.UserInfoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.redisson.api.RedissonClient;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.stream.Collectors;

@Log4j2
@Service
@RequiredArgsConstructor
public class UserInfoServiceImpl extends ServiceImpl<UserInfoMapper, UserInfo> implements UserInfoService {

    private final UserInfoMapper userInfoMapper;
    private final RedisUtil redisUtil;
    private final MQUtil mqUtil;
    private final PostFeignClient postFeignClient;
    private final ClubFeignClient clubFeignClient;
    private final UploadFeignClient uploadFeignClient;
    private final RedissonClient redissonClient;
    private final TransactionTemplate transactionTemplate;

    /**
     * 根据用户ID集合批量获取用户信息
     * @param ids 用户ID集合
     * @return 返回用户ID与用户信息的映射Map
     */
    @Override
    public Map<Long, UserBriefDto> getUserInfosByIds(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return new HashMap<>();
        }

        // 先从缓存获取
        Map<Long, UserBriefDto> cache = getFromCache(ids);

        // 提取缓存中的用户ID
        Set<Long> cachedIds = cache.keySet();

        // 全部命中缓存，直接返回
        if (ids.size() == cachedIds.size()) return cache;

        // 获取未命中的用户ID
        Set<Long> needQueryIds = ids.stream()
                .filter(e -> !cachedIds.contains(e))
                .collect(Collectors.toSet());

        // 从数据库中查询
        Map<Long, UserBriefDto> result = getFromDb(needQueryIds);

        // 返回结果
        result.putAll(cache);
        return result;
    }

    private Map<Long, UserBriefDto> getFromCache(Set<Long> ids){
        List<String> keys = new ArrayList<>();
        // 批量构建缓存键
        ids.forEach(id -> {
            keys.add(CacheKeyUtil.buildCacheKey(CacheKey.USER_BRIEF_INFO, id));
        });
        // 批量从缓存中获取用户信息<Key，UserBriefDto>
        Map<String, UserBriefDto> cacheUsersMap = redisUtil.get(keys, new TypeReference<>() {});
        // 将缓存中的用户信息转换为<UserId, UserBriefDto>
        return cacheUsersMap.entrySet().stream()
                .collect(Collectors.toMap(
                        entry -> Long.valueOf(CacheKeyUtil.demolishCacheKey(entry.getKey(), CacheKey.USER_BRIEF_INFO)),
                        Map.Entry::getValue
                ));
    }

    private Map<Long, UserBriefDto> getFromDb(Set<Long> needQueryIds) {
        // TODO: 加 Redisson锁
        List <String> locks = new ArrayList<>();
        for (Long id : needQueryIds){
            String lockKey = CacheKeyUtil.buildLockKey(CacheKey.USER_BRIEF_INFO, id);
            locks.add(lockKey);
        }

        // 查询数据库
        List<UserInfo> foundUsers = this.listByIds(needQueryIds);
        Map<Long, UserBriefDto> result = new HashMap<>();

        // 处理查询到的用户,批量写入缓存
        if (foundUsers != null && !foundUsers.isEmpty()){
            result = foundUsers.stream()
                    .collect(Collectors.toMap(
                            UserInfo::getId,
                            user -> new UserBriefDto(user.getId(), user.getName(), user.getAvatar())
                    ));
            // 批量写入缓存
            Map<String, UserBriefDto> cacheMap = foundUsers.stream()
                    .collect(Collectors.toMap(
                            user -> CacheKeyUtil.buildCacheKey(CacheKey.USER_BRIEF_INFO, user.getId()),
                            user -> new UserBriefDto(user.getId(), user.getName(), user.getAvatar())
                    ));
            redisUtil.set(cacheMap, CacheSpec.ActionCache.USER_INFO_CACHE_TTL,true);

            // 获取找到的用户ID
            Set<Long> foundIds = foundUsers.stream()
                    .map(UserInfo::getId)
                    .collect(Collectors.toSet());
            // 从需要查询的用户ID中移除已找到的用户ID，剩下的就是数据库中不存在的用户ID
            needQueryIds.removeAll(foundIds);
        }
        // 缓存未找到的用户信息,防止缓存击穿
        Map<String, UserBriefDto> cacheMap = needQueryIds.stream()
                .collect(Collectors.toMap(
                        id -> CacheKeyUtil.buildCacheKey(CacheKey.USER_BRIEF_INFO, id),
                        UserBriefDto::buildEmpty
                ));
        redisUtil.set(cacheMap, CacheSpec.ActionCache.USER_INFO_CACHE_TTL,true);
        // 返回结果
        return result;
    }

    /**
     * 根据用户ID获取用户信息
     * @param id 用户ID
     * @return 返回用户信息
     */
    @Override
    @RedisCacheable(value = CacheKey.USER_BRIEF_INFO, key = "#id")
    public UserBriefDto getUserBriefDtoById(Long id) {
        return userInfoMapper.selectUserBriefDtoById(id);
    }

    @Override
    public UserInfoVo getUserInfoDtoById(Long id) {
        UserInfoVo vo = userInfoMapper.selectUserInfoById(id);
        Integer postCount = postFeignClient.getPostCountByUser(id);
        Integer joinCount = clubFeignClient.getJoinedCountByUser(id);
        return UserInfoVo.builder()
                .id(vo.getId())
                .name(vo.getName())
                .avatar(vo.getAvatar())
                .gender(vo.getGender())
                .motto(vo.getMotto())
                .fansCont(vo.getFansCont())
                .followCont(vo.getFollowCont())
                .postCont(postCount)
                .joinedClubCont(joinCount)
                .build();
    }

    /**
     * 更新用户信息
     * @param user 用户信息
     * @return 返回更新后的用户信息
     */
    @Override
    @Transactional
    @CacheEvict(value = CacheKey.USER_BRIEF_INFO, key = "#user.id")
    public UpdateUserInfoDto updateUser(UpdateUserInfoDto user) {
        return updateUserInDatabase(user);
    }

    /**
     * 只做本地库更新，调用方负责事务边界。
     */
    private UpdateUserInfoDto updateUserInDatabase(UpdateUserInfoDto user) {
        UserInfo userInfo = UserInfo.builder()
                .id(user.getId())
                .name(user.getName())
                .avatar(user.getAvatar())
                .gender(user.getGender())
                .birthday(user.getBirthday())
                .address(user.getAddress())
                .motto(user.getMotto())
                .build();
        if(userInfoMapper.updateInfo(userInfo) > 0){
            return user;
        }else {
            throw new BusinessException(UserApiStatus.DATABASE_ERROR);
        }
    }

    /**
     * 确认头像：远端转正成功后再写头像。
     * <p>
     * 转正必须留在数据库事务之外；这里不调用本 Bean 的 {@link #updateUser}，而是远程调用完成后再用
     * {@link TransactionTemplate} 开启只包裹本地写库的事务，避免自调用绕过事务和缓存代理。
     */
    @Override
    @CacheEvict(value = CacheKey.USER_BRIEF_INFO, key = "#userId")
    public String resolve(Long userId, String objectName) {
        if (userId == null) {
            throw new BusinessException(UserApiStatus.UNAUTHORIZED);
        }
        if (!StringUtils.hasText(objectName) || objectName.contains("..")) {
            throw new BusinessException(UserApiStatus.INVALID_PARAM);
        }
        requireOwned(objectName, userId);

        String finalObjectName = isTmpKey(objectName) ? promote(userId, objectName) : objectName;
        UpdateUserInfoDto update = UpdateUserInfoDto.builder()
                .id(userId)
                .avatar(finalObjectName)
                .build();
        transactionTemplate.executeWithoutResult(status -> updateUserInDatabase(update));

        log.info("头像直传确认完成: userId={}, objectName={}", userId, finalObjectName);
        return finalObjectName;
    }

    /**
     * 确定最终头像 Key：{@code tmp/} 开头的先转正，已经是正式 Key 的直接沿用（重复确认幂等）。
     */
    private String promote(Long userId, String objectName) {
        List<FilePromoteItem> items;
        try {
            items = uploadFeignClient.promote(List.of(objectName));
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("头像转正调用失败: userId={}, objectName={}", userId, objectName, e);
            throw new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        }
        if (items == null || items.size() != 1 || items.get(0) == null
                || !items.get(0).succeeded() || items.get(0).finalObjectName() == null) {
            throw mapPromoteFailure(items);
        }
        return items.get(0).finalObjectName();
    }

    private BusinessException mapPromoteFailure(List<FilePromoteItem> items) {
        if (items == null || items.isEmpty() || items.get(0) == null) {
            return new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        }
        Integer code = items.get(0).code();
        if (code == null) {
            return new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        }
        return switch (code) {
            case 404 -> new BusinessException(UserApiStatus.AVATAR_NOT_UPLOADED);
            case 403 -> new BusinessException(UserApiStatus.NOT_OWNER);
            case 400 -> new BusinessException(UserApiStatus.AVATAR_FORMAT_ERROR);
            default -> new BusinessException(UserApiStatus.AVATAR_UPLOAD_UNAVAILABLE);
        };
    }

    private boolean isTmpKey(String objectName) {
        return objectName.startsWith("tmp/");
    }

    /**
     * Key 必须落在当前用户自己的命名空间下（{@code tmp/{userId}/...} 或 {@code {userId}/...}）
     */
    private void requireOwned(String objectName, Long userId) {
        String expected = isTmpKey(objectName) ? "tmp/" + userId + "/" : userId + "/";
        if (!objectName.startsWith(expected)) {
            throw new BusinessException(UserApiStatus.NOT_OWNER);
        }
    }
}
