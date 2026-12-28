package com.weave.user.feign;

import com.weave.user.feign.fallback.ClubFeignClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(
        name ="/club-service",
        path="/api/club",
        fallbackFactory = ClubFeignClientFallbackFactory.class)
public interface ClubFeignClient {

    /**
     * 获取用户加入的社团数量
     */
    @GetMapping("/internal/club/joined/{userId}")
    Integer getJoinedCountByUser(@PathVariable Long userId);
}
