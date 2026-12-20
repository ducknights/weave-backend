package com.weave.notification;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 通知域（独立服务 + 独立库）。
 * <p>
 * 拆分边界：
 * <ul>
 *   <li>入口：MQ（{@code notification_create_queue}）+ HTTP {@code /api/notification/**}；</li>
 *   <li>存储：独立库 {@code weave-notification}，与私信库 {@code weave-message} 无任何外键/联表；</li>
 *   <li>出口：只发 MQ（{@code push.exchange}），不持有长连接 —— 推送由 ws-service 完成。</li>
 * </ul>
 * 与私信域之间<b>没有跨域事务、没有跨域调用</b>，这是本次拆分零风险的前提。
 */
@SpringBootApplication
@EnableCaching
@EnableFeignClients
public class NotificationMainApplication {
    public static void main(String[] args) {
        SpringApplication.run(NotificationMainApplication.class, args);
    }
}
