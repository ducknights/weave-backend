package com.weave.file.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Data
@Component
@ConfigurationProperties(prefix = "weave.file.promote")
public class PromoteProperties {

    /**
     * 单次保存最多同时复制多少个对象
     */
    private int poolSize = 8;

    /**
     * 容器关闭时等待在途复制完成的时间
     */
    private Duration awaitTermination = Duration.ofSeconds(5);
}
