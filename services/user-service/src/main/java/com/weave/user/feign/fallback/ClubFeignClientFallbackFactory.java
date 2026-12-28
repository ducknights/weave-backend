package com.weave.user.feign.fallback;

import com.weave.user.exception.BusinessException;
import com.weave.user.feign.ClubFeignClient;
import com.weave.user.model.eunms.UserApiStatus;
import lombok.extern.log4j.Log4j2;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

@Log4j2
@Component
public class ClubFeignClientFallbackFactory implements FallbackFactory<ClubFeignClient> {

    @Override
    public ClubFeignClient create(Throwable cause) {
        log.error("PostFeignClient 熔断: {}", cause.getMessage());
        return userId -> {
            throw new BusinessException(UserApiStatus.THIRD_PARTY_API_ERROR);
        };
    }
}
