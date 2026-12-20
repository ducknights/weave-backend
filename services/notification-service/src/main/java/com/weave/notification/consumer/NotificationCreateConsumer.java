package com.weave.notification.consumer;

import com.rabbitmq.client.Channel;
import com.weave.notification.service.NotificationPusher;
import com.weave.notification.service.NotificationService;
import com.weave.model.model.dto.NotificationMessageDto;
import com.weave.rabbitmq.constant.MQueue;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 通知落库消费者 —— 只做落库，确认即真相。
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class NotificationCreateConsumer {

    private final NotificationService notificationService;
    private final NotificationPusher notificationPusher;

    @RabbitListener(queues = MQueue.NOTIFICATION_CREATE_QUEUE)
    public void onCreate(NotificationMessageDto message, Channel channel,
                         @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            // 落库：返回 null 表示这条消息本就不该产生通知（自己赞自己等）
            Long notificationId = notificationService.create(message);
            // 投递推送任务：失败只丢实时推送，不影响落库结果
            notificationPusher.enqueue(notificationId);
            // 手动确认
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            // 重试多半也没用（数据不合法等），直接进死信，避免无限重投
            log.error("通知落库失败，消息转入死信: {}", message, e);
            channel.basicNack(deliveryTag, false, false);
        }
    }
}
