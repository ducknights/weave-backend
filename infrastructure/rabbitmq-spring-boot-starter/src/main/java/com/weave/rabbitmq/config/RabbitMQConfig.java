package com.weave.rabbitmq.config;

import com.weave.rabbitmq.constant.MQueue;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ 基础设施装配。
 * <p>
 * 转换器通过下面的 {@link MessageConverter} Bean 自动被 Boot 采用，
 * 因此不需要也不应该再手工装配模板与容器工厂。
 */
@Configuration
@ConditionalOnClass(RabbitTemplate.class)
public class RabbitMQConfig {

    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    // 交换机
    @Bean
    public TopicExchange topicExchange() {
        return new TopicExchange(MQueue.TOPIC_EXCHANGE);
    }
    @Bean
    public TopicExchange dlxExchange() {
        return new TopicExchange(MQueue.DLX_EXCHANGE);
    }

    /**
     * 构建带死信配置的持久化队列
     */
    private static Queue durableQueueWithDlq(String queueName, String dlqRoutingKey) {
        return QueueBuilder.durable(queueName)
                .withArgument("x-message-ttl", 300000)
                .withArgument("x-dead-letter-exchange", MQueue.DLX_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", dlqRoutingKey)
                .build();
    }

    /**
     * 构建无死信配置的持久化队列
     */
    private static Queue durableQueue(String queueName) {
        return QueueBuilder.durable(queueName)
                .withArgument("x-message-ttl", 300000)
                .build();
    }

    // 验证码队列
    @Bean
    public Queue captchaQueue() {
        return durableQueue(MQueue.CAPTCHA_QUEUE);
    }
    @Bean
    public Binding captchaBinding(Queue captchaQueue, TopicExchange topicExchange) {
        return BindingBuilder.bind(captchaQueue).to(topicExchange).with(MQueue.CAPTCHA_ROUTING_KEY);
    }

    // 用户缓存队列
    @Bean
    public Queue userInfoQueue() {
        return durableQueueWithDlq(MQueue.USER_CACHE_QUEUE, MQueue.USER_CACHE_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding userInfoBinding(Queue userInfoQueue, TopicExchange topicExchange) {
        return BindingBuilder.bind(userInfoQueue).to(topicExchange).with(MQueue.USER_CACHE_ROUTING_KEY);
    }

    @Bean
    public Queue userInfoDlq() {
        return QueueBuilder.durable(MQueue.USER_CACHE_DLQ).build();
    }

    @Bean
    public Binding userInfoDlqBinding(Queue userInfoDlq, TopicExchange dlxExchange) {
        return BindingBuilder.bind(userInfoDlq).to(dlxExchange).with(MQueue.USER_CACHE_DLQ_ROUTING_KEY);
    }

    // 审核队列
    @Bean
    public Queue auditQueue() {
        return durableQueueWithDlq(MQueue.AUDIT_QUEUE, MQueue.AUDIT_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding auditVideoBinding(Queue auditQueue, TopicExchange topicExchange) {
        return BindingBuilder.bind(auditQueue).to(topicExchange).with(MQueue.AUDIT_ROUTING_KEY);
    }

    @Bean
    public Queue auditDlq() {
        return QueueBuilder.durable(MQueue.AUDIT_DLQ).build();
    }

    @Bean
    public Binding auditDlqBinding(Queue auditDlq, TopicExchange dlxExchange) {
        return BindingBuilder.bind(auditDlq).to(dlxExchange).with(MQueue.AUDIT_DLQ_ROUTING_KEY);
    }

    // 结果队列

    @Bean
    public Queue resultQueue() {
        return durableQueueWithDlq(MQueue.RESULT_QUEUE, MQueue.RESULT_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding resultBinding(Queue resultQueue, TopicExchange topicExchange) {
        return BindingBuilder.bind(resultQueue).to(topicExchange).with(MQueue.RESULT_ROUTING_KEY);
    }

    @Bean
    public Queue resultDlq() {
        return QueueBuilder.durable(MQueue.RESULT_DLQ).build();
    }

    @Bean
    public Binding resultDlqBinding(Queue resultDlq, TopicExchange dlxExchange) {
        return BindingBuilder.bind(resultDlq).to(dlxExchange).with(MQueue.RESULT_DLQ_ROUTING_KEY);
    }

    // 帖子行为队列

    @Bean
    public Queue postActionQueue1() {
        return durableQueueWithDlq(MQueue.POST_ACTION_QUEUE_1, MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding postActionBinding(Queue postActionQueue1, TopicExchange topicExchange) {
        return BindingBuilder.bind(postActionQueue1).to(topicExchange).with(MQueue.POST_ACTION_ROUTING_KEY);
    }

    @Bean
    public Queue postActionDlq1() {
        return QueueBuilder.durable(MQueue.POST_ACTION_DLQ_1).build();
    }

    @Bean
    public Binding postActionDlqBinding1(Queue postActionDlq1, TopicExchange dlxExchange) {
        return BindingBuilder.bind(postActionDlq1).to(dlxExchange).with(MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    @Bean
    public Queue postActionQueue2() {
        return durableQueueWithDlq(MQueue.POST_ACTION_QUEUE_2, MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding postActionBinding2(Queue postActionQueue2, TopicExchange topicExchange) {
        return BindingBuilder.bind(postActionQueue2).to(topicExchange).with(MQueue.POST_ACTION_ROUTING_KEY);
    }

    @Bean
    public Queue postActionDlq2() {
        return QueueBuilder.durable(MQueue.POST_ACTION_DLQ_2).build();
    }

    @Bean
    public Binding postActionDlqBinding2(Queue postActionDlq2, TopicExchange dlxExchange) {
        return BindingBuilder.bind(postActionDlq2).to(dlxExchange).with(MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    @Bean
    public Queue postActionQueue3() {
        return durableQueueWithDlq(MQueue.POST_ACTION_QUEUE_3, MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding postActionBinding3(Queue postActionQueue3, TopicExchange topicExchange) {
        return BindingBuilder.bind(postActionQueue3).to(topicExchange).with(MQueue.POST_ACTION_ROUTING_KEY);
    }

    @Bean
    public Queue postActionDlq3() {
        return QueueBuilder.durable(MQueue.POST_ACTION_DLQ_3).build();
    }

    @Bean
    public Binding postActionDlqBinding3(Queue postActionDlq3, TopicExchange dlxExchange) {
        return BindingBuilder.bind(postActionDlq3).to(dlxExchange).with(MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    // 帖子行为队列 4：只给通知用，与计数 / 推荐 / 我的点赞互不影响
    @Bean
    public Queue postActionQueue4() {
        return durableQueueWithDlq(MQueue.POST_ACTION_QUEUE_4, MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding postActionBinding4(Queue postActionQueue4, TopicExchange topicExchange) {
        return BindingBuilder.bind(postActionQueue4).to(topicExchange).with(MQueue.POST_ACTION_ROUTING_KEY);
    }

    @Bean
    public Queue postActionDlq4() {
        return QueueBuilder.durable(MQueue.POST_ACTION_DLQ_4).build();
    }

    @Bean
    public Binding postActionDlqBinding4(Queue postActionDlq4, TopicExchange dlxExchange) {
        return BindingBuilder.bind(postActionDlq4).to(dlxExchange).with(MQueue.POST_ACTION_DLQ_ROUTING_KEY);
    }

    // 帖子同步队列

    @Bean
    public Queue postSyncQueue() {
        return durableQueueWithDlq(MQueue.POST_SYNC_QUEUE, MQueue.POST_SYNC_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding postSyncBinding(Queue postSyncQueue, TopicExchange topicExchange) {
        return BindingBuilder.bind(postSyncQueue).to(topicExchange).with(MQueue.POST_SYNC_ROUTING_KEY);
    }

    @Bean
    public Queue postSyncDlq() {
        return QueueBuilder.durable(MQueue.POST_SYNC_DLQ).build();
    }

    @Bean
    public Binding postSyncDlqBinding(Queue postSyncDlq, TopicExchange dlxExchange) {
        return BindingBuilder.bind(postSyncDlq).to(dlxExchange).with(MQueue.POST_SYNC_DLQ_ROUTING_KEY);
    }

    // 帖子缓存队列
    @Bean
    public Queue postCacheQueue() {
        return durableQueueWithDlq(MQueue.POST_CACHE_QUEUE, MQueue.POST_CACHE_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding postCacheBinding(Queue postCacheQueue, TopicExchange topicExchange) {
        return BindingBuilder.bind(postCacheQueue).to(topicExchange).with(MQueue.POST_CACHE_ROUTING_KEY);
    }

    @Bean
    public Queue postCacheDlq() {
        return QueueBuilder.durable(MQueue.POST_CACHE_DLQ).build();
    }

    @Bean
    public Binding postCacheDlqBinding(Queue postCacheDlq, TopicExchange dlxExchange) {
        return BindingBuilder.bind(postCacheDlq).to(dlxExchange).with(MQueue.POST_CACHE_DLQ_ROUTING_KEY);
    }

    // 推送交换机（私信 + 通知共用）
    // fanout 广播：每个持有长连接的实例各有一条匿名队列，
    // 队列由 ws-service 自己声明（PushQueueConfig），这里只声明交换机。
    @Bean
    public FanoutExchange pushExchange() {
        return new FanoutExchange(MQueue.PUSH_EXCHANGE);
    }

    // 通知落库队列：单点消费，带死信
    @Bean
    public TopicExchange notificationExchange() {
        return new TopicExchange(MQueue.NOTIFICATION_EXCHANGE);
    }

    @Bean
    public Queue notificationCreateQueue() {
        return durableQueueWithDlq(MQueue.NOTIFICATION_CREATE_QUEUE, MQueue.NOTIFICATION_CREATE_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding notificationCreateBinding(Queue notificationCreateQueue, TopicExchange notificationExchange) {
        return BindingBuilder.bind(notificationCreateQueue)
                .to(notificationExchange)
                .with(MQueue.NOTIFICATION_CREATE_ROUTING_KEY);
    }

    @Bean
    public Queue notificationCreateDlq() {
        return QueueBuilder.durable(MQueue.NOTIFICATION_CREATE_DLQ).build();
    }

    @Bean
    public Binding notificationCreateDlqBinding(Queue notificationCreateDlq, TopicExchange dlxExchange) {
        return BindingBuilder.bind(notificationCreateDlq)
                .to(dlxExchange)
                .with(MQueue.NOTIFICATION_CREATE_DLQ_ROUTING_KEY);
    }

    // 通知推送队列：落库确认之后单独一跳，组装载荷（昵称、未读数）再广播到 push.exchange。
    // 与落库队列分开是为了让"落库失败"和"推送失败"各自进各自的死信，互不污染。
    @Bean
    public Queue notificationPushQueue() {
        return durableQueueWithDlq(MQueue.NOTIFICATION_PUSH_QUEUE, MQueue.NOTIFICATION_PUSH_DLQ_ROUTING_KEY);
    }

    @Bean
    public Binding notificationPushBinding(Queue notificationPushQueue, TopicExchange notificationExchange) {
        return BindingBuilder.bind(notificationPushQueue)
                .to(notificationExchange)
                .with(MQueue.NOTIFICATION_PUSH_ROUTING_KEY);
    }

    @Bean
    public Queue notificationPushDlq() {
        return QueueBuilder.durable(MQueue.NOTIFICATION_PUSH_DLQ).build();
    }

    @Bean
    public Binding notificationPushDlqBinding(Queue notificationPushDlq, TopicExchange dlxExchange) {
        return BindingBuilder.bind(notificationPushDlq)
                .to(dlxExchange)
                .with(MQueue.NOTIFICATION_PUSH_DLQ_ROUTING_KEY);
    }

    // 异步缓存队列
    @Bean
    public Queue asyncCacheQueue() {
        return durableQueue(MQueue.ASYNC_CACHE_QUEUE);
    }
    @Bean
    public Binding asyncCacheBinding(Queue asyncCacheQueue, TopicExchange topicExchange) {
        return BindingBuilder.bind(asyncCacheQueue).to(topicExchange).with(MQueue.ASYNC_CACHE_ROUTING_KEY);
    }
}
