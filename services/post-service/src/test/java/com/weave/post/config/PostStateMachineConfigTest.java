package com.weave.post.config;

import com.weave.post.model.enums.PostStateEvent;
import com.weave.post.model.enums.PostStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineEventResult;
import org.springframework.statemachine.config.StateMachineFactory;
import org.springframework.statemachine.support.DefaultStateMachineContext;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 直接加载真实的 {@link PostStateMachineConfig}，验证统一状态机允许/拒绝的跃迁矩阵。
 */
@DisplayName("PostStateMachineConfig 统一状态机跃迁矩阵")
class PostStateMachineConfigTest {

    private static AnnotationConfigApplicationContext context;
    private static StateMachineFactory<PostStatus, PostStateEvent> factory;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void setUp() {
        context = new AnnotationConfigApplicationContext();
        context.register(PostStateMachineConfig.class);
        context.refresh();
        factory = context.getBean(StateMachineFactory.class);
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    private StateMachineEventResult.ResultType fire(PostStatus from, PostStateEvent event) {
        StateMachine<PostStatus, PostStateEvent> machine = factory.getStateMachine();
        machine.stopReactively().block();
        machine.getStateMachineAccessor().doWithAllRegions(accessor ->
                accessor.resetStateMachineReactively(
                        new DefaultStateMachineContext<>(from, null, null, null)).block());
        machine.startReactively().block();
        StateMachineEventResult<PostStatus, PostStateEvent> result = machine
                .sendEvent(Mono.just(MessageBuilder.withPayload(event).build()))
                .blockLast();
        assertNotNull(result);
        return result.getResultType();
    }

    @Test
    @DisplayName("草稿链路合法跃迁全部被接受")
    void draftLifecycleTransitionsAccepted() {
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.DRAFT, PostStateEvent.SUBMIT));
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.PENDING, PostStateEvent.REJECT));
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.REJECTED, PostStateEvent.REVISE));
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.REJECTED, PostStateEvent.SUBMIT));
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.PENDING, PostStateEvent.APPROVE));
    }

    @Test
    @DisplayName("发布后状态合法跃迁：PUBLIC↔HIDDEN、PUBLIC/HIDDEN→DELETED 被接受")
    void publishedLifecycleTransitionsAccepted() {
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.PUBLIC, PostStateEvent.HIDE));
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.HIDDEN, PostStateEvent.RESTORE));
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.PUBLIC, PostStateEvent.DELETE));
        assertEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.HIDDEN, PostStateEvent.DELETE));
    }

    @Test
    @DisplayName("非法跃迁被拒绝：不能跳审核、不能对草稿隐藏、DELETED 是终态")
    void illegalTransitionsDenied() {
        assertNotEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.DRAFT, PostStateEvent.APPROVE));
        assertNotEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.REJECTED, PostStateEvent.APPROVE));
        assertNotEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.DRAFT, PostStateEvent.HIDE));
        assertNotEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.PENDING, PostStateEvent.HIDE));
        assertNotEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.DELETED, PostStateEvent.RESTORE));
        assertNotEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.DELETED, PostStateEvent.DELETE));
        assertNotEquals(StateMachineEventResult.ResultType.ACCEPTED, fire(PostStatus.PUBLIC, PostStateEvent.REVISE));
    }
}
