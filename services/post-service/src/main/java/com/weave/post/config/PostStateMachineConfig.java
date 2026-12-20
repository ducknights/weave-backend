package com.weave.post.config;

import com.weave.post.model.enums.PostStateEvent;
import com.weave.post.model.enums.PostStatus;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Configuration;
import org.springframework.statemachine.config.EnableStateMachineFactory;
import org.springframework.statemachine.config.EnumStateMachineConfigurerAdapter;
import org.springframework.statemachine.config.builders.StateMachineStateConfigurer;
import org.springframework.statemachine.config.builders.StateMachineTransitionConfigurer;

import java.util.EnumSet;

/**
 * 内容（帖子）唯一状态机。
 * <p>
 * 草稿态（DRAFT/PENDING/REJECTED）与发布态（PUBLIC/HIDDEN/DELETED）在同一个 {@link PostStatus} 里，
 * 不再有独立的草稿状态机；APPROVED/ARCHIVED 这两个拆分残留的中间状态已删除。
 * 只有 DELETED 是终态，PUBLIC 仍可继续隐藏/恢复/删除。
 */
@Log4j2
@Configuration
@EnableStateMachineFactory(name = "postStateMachineFactory")
public class PostStateMachineConfig extends EnumStateMachineConfigurerAdapter<PostStatus, PostStateEvent> {

    @Override
    public void configure(StateMachineStateConfigurer<PostStatus, PostStateEvent> states) throws Exception {
        states
                .withStates()
                .initial(PostStatus.DRAFT)
                .end(PostStatus.DELETED)
                .states(EnumSet.allOf(PostStatus.class));
    }

    @Override
    public void configure(StateMachineTransitionConfigurer<PostStatus, PostStateEvent> transitions) throws Exception {
        transitions
                // 提交审核: DRAFT -> PENDING
                .withExternal()
                    .source(PostStatus.DRAFT).target(PostStatus.PENDING)
                    .event(PostStateEvent.SUBMIT)
                    .action(context -> log.info("草稿已提交审核"))
                    .and()

                // 驳回后重新提交审核: REJECTED -> PENDING
                .withExternal()
                    .source(PostStatus.REJECTED).target(PostStatus.PENDING)
                    .event(PostStateEvent.SUBMIT)
                    .action(context -> log.info("驳回草稿重新提交审核"))
                    .and()

                // 被驳回后重新编辑: REJECTED -> DRAFT
                .withExternal()
                    .source(PostStatus.REJECTED).target(PostStatus.DRAFT)
                    .event(PostStateEvent.REVISE)
                    .action(context -> log.info("驳回草稿重新编辑"))
                    .and()

                // 审核通过并直接发布: PENDING -> PUBLIC（同一次转换，不再经过 APPROVED/ARCHIVED）
                .withExternal()
                    .source(PostStatus.PENDING).target(PostStatus.PUBLIC)
                    .event(PostStateEvent.APPROVE)
                    .action(context -> log.info("草稿审核通过并发布"))
                    .and()

                // 审核驳回: PENDING -> REJECTED
                .withExternal()
                    .source(PostStatus.PENDING).target(PostStatus.REJECTED)
                    .event(PostStateEvent.REJECT)
                    .action(context -> log.info("草稿审核驳回"))
                    .and()

                // 隐藏已发布帖子: PUBLIC -> HIDDEN
                .withExternal()
                    .source(PostStatus.PUBLIC).target(PostStatus.HIDDEN)
                    .event(PostStateEvent.HIDE)
                    .action(context -> log.info("帖子已隐藏"))
                    .and()

                // 恢复隐藏帖子: HIDDEN -> PUBLIC
                .withExternal()
                    .source(PostStatus.HIDDEN).target(PostStatus.PUBLIC)
                    .event(PostStateEvent.RESTORE)
                    .action(context -> log.info("帖子已恢复显示"))
                    .and()

                // 删除已发布帖子: PUBLIC -> DELETED
                .withExternal()
                    .source(PostStatus.PUBLIC).target(PostStatus.DELETED)
                    .event(PostStateEvent.DELETE)
                    .action(context -> log.info("已发布帖子已删除"))
                    .and()

                // 删除隐藏帖子: HIDDEN -> DELETED
                .withExternal()
                    .source(PostStatus.HIDDEN).target(PostStatus.DELETED)
                    .event(PostStateEvent.DELETE)
                    .action(context -> log.info("隐藏帖子已删除"))
        ;
    }
}
