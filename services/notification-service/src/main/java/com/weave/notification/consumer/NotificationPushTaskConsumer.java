package com.weave.notification.consumer;

import com.rabbitmq.client.Channel;
import com.weave.notification.model.dto.NotificationPushDto;
import com.weave.notification.model.dto.NotificationPushTaskDto;
import com.weave.notification.service.NotificationPusher;
import com.weave.notification.service.NotificationService;
import com.weave.rabbitmq.constant.MQueue;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 通知推送任务消费者 —— 落库之后再推送通知
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class NotificationPushTaskConsumer {

    private final NotificationService notificationService;
    private final NotificationPusher notificationPusher;

    @RabbitListener(queues = MQueue.NOTIFICATION_PUSH_QUEUE)
    public void onPushTask(NotificationPushTaskDto task, Channel channel,
                           @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            NotificationPushDto payload = notificationService.buildPushPayload(
                    task == null ? null : task.getNotificationId());
            // 载荷为空（通知已被删除）时 push 内部直接忽略，同样算处理完成
            notificationPusher.push(payload);
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            log.error("通知推送任务处理失败，转入死信: {}", task, e);
            channel.basicNack(deliveryTag, false, false);
        }
    }
}
