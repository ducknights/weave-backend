package com.weave.rabbitmq.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerEndpoint;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归测试：starter 不得再自定义 {@code RabbitTemplate} / {@code rabbitListenerContainerFactory}，
 * 否则会把 Boot 的自动配置顶掉，{@code spring.rabbitmq.*} 的配置静默失效。
 * <p>
 * 这里用 {@link ApplicationContextRunner} 离线断言，不需要真实 broker：
 * 容器只是被创建、不会被启动。
 */
class RabbitMQConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RabbitAutoConfiguration.class))
            .withUserConfiguration(com.weave.rabbitmq.auto.RabbitMQAutoConfiguration.class)
            .withPropertyValues("spring.rabbitmq.host=localhost", "spring.rabbitmq.port=5672");

    private SimpleMessageListenerContainer containerFrom(
            org.springframework.context.ApplicationContext context) {
        SimpleRabbitListenerContainerFactory factory =
                context.getBean("rabbitListenerContainerFactory", SimpleRabbitListenerContainerFactory.class);
        SimpleRabbitListenerEndpoint endpoint = new SimpleRabbitListenerEndpoint();
        endpoint.setId("test-endpoint");
        endpoint.setQueueNames("test.queue");
        endpoint.setMessageListener(message -> { });
        return (SimpleMessageListenerContainer) factory.createListenerContainer(endpoint);
    }

    @Test
    @DisplayName("yml 的 listener.simple.* 会作用到默认容器工厂")
    void listenerPropertiesAreApplied() {
        runner.withPropertyValues(
                        "spring.rabbitmq.listener.simple.acknowledge-mode=manual",
                        "spring.rabbitmq.listener.simple.prefetch=42",
                        "spring.rabbitmq.listener.simple.concurrency=2",
                        "spring.rabbitmq.listener.simple.max-concurrency=5")
                .run(context -> {
                    SimpleMessageListenerContainer container = containerFrom(context);
                    assertEquals(AcknowledgeMode.MANUAL, container.getAcknowledgeMode());
                    assertEquals(42, ReflectionTestUtils.getField(container, "prefetchCount"));
                    assertEquals(2, ReflectionTestUtils.getField(container, "concurrentConsumers"));
                    assertEquals(5, ReflectionTestUtils.getField(container, "maxConcurrentConsumers"));
                });
    }

    @Test
    @DisplayName("publisher-confirm-type / publisher-returns 重新生效")
    void publisherConfirmsAreApplied() {
        runner.withPropertyValues(
                        "spring.rabbitmq.publisher-confirm-type=correlated",
                        "spring.rabbitmq.publisher-returns=true")
                .run(context -> {
                    CachingConnectionFactory connectionFactory =
                            context.getBean("rabbitConnectionFactory", CachingConnectionFactory.class);
                    // CORRELATED：开启 confirm，但不走 simple 模式
                    assertTrue(connectionFactory.isPublisherConfirms());
                    assertFalse(connectionFactory.isSimplePublisherConfirms());
                    assertTrue(connectionFactory.isPublisherReturns());
                });
    }

    @Test
    @DisplayName("未配置 confirm 时不会被误开")
    void publisherConfirmsOffByDefault() {
        runner.run(context -> {
            CachingConnectionFactory connectionFactory =
                    context.getBean("rabbitConnectionFactory", CachingConnectionFactory.class);
            assertFalse(connectionFactory.isPublisherConfirms());
        });
    }

    @Test
    @DisplayName("RabbitTemplate 由 Boot 创建，且采用 starter 的 JSON 转换器")
    void rabbitTemplateUsesJsonConverter() {
        runner.run(context -> {
            RabbitTemplate template = context.getBean(RabbitTemplate.class);
            assertNotNull(template.getMessageConverter());
            assertTrue(template.getMessageConverter() instanceof Jackson2JsonMessageConverter);
        });
    }
}
