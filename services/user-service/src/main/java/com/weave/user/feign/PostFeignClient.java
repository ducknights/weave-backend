package com.weave.user.feign;

import com.weave.model.model.dto.PostDetailVo;
import com.weave.user.feign.fallback.PostFeignClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/**
 * 帖子服务远程调用接口
 */
@FeignClient(
        name = "post-service",
        path = "/api/post",
        fallbackFactory = PostFeignClientFallbackFactory.class)
public interface PostFeignClient {

    /**
     * 根据用户ID获取该用户的帖子列表
     * @param userId 用户ID
     * @return 帖子列表
     */
    @GetMapping("/internal/postCount/{userId}")
    Integer getPostCountByUser(@PathVariable Long userId);

    /**
     * 根据ID列表批量获取帖子
     * @param postIds 帖子ID列表
     * @return 帖子列表
     */
    @PostMapping("/batch")
    List<PostDetailVo> getPostsByIds(@RequestBody List<Long> postIds);
}
