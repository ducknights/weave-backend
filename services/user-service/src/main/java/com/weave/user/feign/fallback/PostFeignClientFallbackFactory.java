package com.weave.user.feign.fallback;

import com.weave.model.model.dto.PostDetailVo;
import com.weave.user.exception.BusinessException;
import com.weave.user.feign.PostFeignClient;
import com.weave.user.model.eunms.UserApiStatus;
import lombok.extern.log4j.Log4j2;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.List;

@Log4j2
@Component
public class PostFeignClientFallbackFactory implements FallbackFactory<PostFeignClient> {

    @Override
    public PostFeignClient create(Throwable cause) {
        log.error("PostFeignClient 熔断: {}", cause.getMessage());
        return new PostFeignClient() {

            @Override
            public Integer getPostCountByUser(Long userId) {
                throw new BusinessException(UserApiStatus.SYSTEM_ERROR);
            }

            @Override
            public List<PostDetailVo> getPostsByIds(List<Long> postIds) {
                throw new BusinessException(UserApiStatus.SYSTEM_ERROR);
            }
        };
    }
}
