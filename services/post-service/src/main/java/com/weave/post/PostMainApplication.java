package com.weave.post;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 内容服务启动类。
 * <p>
 * 只有一个领域根包 {@code com.weave.post}：原 draft-service 的投稿/审核已并成同一个 Post 聚合
 * （草稿是 Post 的状态，不再是独立实体/包），与已发布内容共用单库 {@code weave-post}。
 * <p>
 * {@code @EnableScheduling} 必须保留：直传孤儿文件清理任务依赖它，漏写不会报错、只是永远不执行。
 */
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.weave.post")
@EnableScheduling
public class PostMainApplication {
    public static void main(String[] args) {
        SpringApplication.run(PostMainApplication.class, args);
    }
}
