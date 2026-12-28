package com.weave.user.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.type.TypeReference;
import com.weave.model.model.dto.UserBriefDto;
import com.weave.model.util.CacheKeyUtil;
import com.weave.rabbitmq.util.MQUtil;
import com.weave.redis.annotation.RedisCacheable;
import com.weave.redis.constant.CacheKey;
import com.weave.redis.util.RedisUtil;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.ClubFeignClient;
import com.weave.user.feign.PostFeignClient;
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
    private final RedissonClient redissonClient;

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
}
