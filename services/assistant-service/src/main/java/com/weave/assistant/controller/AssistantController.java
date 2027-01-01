package com.weave.assistant.controller;

import com.weave.assistant.model.QuestionDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 校园助手对外接口。
 * <p>
 * 当前为重构后的骨架：旧的 gRPC → Python 链路已下线，
 * 新的「读 wiki 选页 + 工具调用 + LLM 流式」实现待接入。
 */
@Log4j2
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {

    /**
     * 健康检查
     */
    @GetMapping("/health")
    public ResponseEntity<String> healthCheck() {
        return ResponseEntity.ok("assistant-service 运行正常");
    }

    /**
     * 流式问答接口（SSE）
     * <p>
     * TODO: 接入 WikiStore（读只读快照选页）与 ActivityTools（实时活动查询），
     * 再由 DeepSeek 流式生成；当前先返回占位信息，保证接口形状不变。
     */
    @PostMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter askStream(@RequestBody QuestionDto questionDto) {
        SseEmitter emitter = new SseEmitter(0L);
        String question = questionDto == null || questionDto.getQuestion() == null
                ? "" : questionDto.getQuestion().trim();

        if (question.isEmpty()) {
            return completeWithMessage(emitter, "[错误] 问题不能为空");
        }

        log.info("收到提问（知识层尚未接入）：{}", question);
        return completeWithMessage(emitter, "[尚未接入] 知识问答链路重构中，暂不能作答");
    }

    private SseEmitter completeWithMessage(SseEmitter emitter, String message) {
        try {
            emitter.send(SseEmitter.event().data(message));
            emitter.complete();
        } catch (Exception ignored) {
        }
        return emitter;
    }
}
