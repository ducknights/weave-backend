package com.weave.assistant.controller;

import com.weave.assistant.model.QuestionDto;
import com.weave.assistant.wiki.WikiPage;
import com.weave.assistant.wiki.WikiStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 校园助手对外接口。
 * <p>
 * 当前进度：知识库快照已接入（{@code /wiki/status}、{@code /wiki/pages}），
 * 「选页 + 生成」尚未实现，问句接口仍是占位。
 */
@Log4j2
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {

    private final WikiStore wikiStore;

    /**
     * 健康检查
     */
    @GetMapping("/health")
    public ResponseEntity<String> healthCheck() {
        return ResponseEntity.ok("assistant-service 运行正常");
    }

    /**
     * 知识库快照状态：页数、快照哈希、按状态/类型分布、加载耗时。
     * 用来确认「配置的目录读到了没有、读到了哪一版」。
     */
    @GetMapping("/wiki/status")
    public Map<String, Object> wikiStatus() {
        WikiStore.Snapshot snapshot = wikiStore.snapshot();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("root", snapshot.root());
        body.put("pages", snapshot.pageCount());
        body.put("snapshot", snapshot.hash());
        body.put("snapshotShort", snapshot.shortHash());
        body.put("byStatus", snapshot.byStatus());
        body.put("byType", snapshot.byType());
        body.put("loadedAt", snapshot.loadedAt().toString());
        body.put("loadMillis", snapshot.loadMillis());
        if (!snapshot.invalidFiles().isEmpty()) {
            body.put("invalidFiles", snapshot.invalidFiles());
        }
        return body;
    }

    /**
     * 列出全部知识页（只给 id / type / status / title，便于快速核对）。
     */
    @GetMapping("/wiki/pages")
    public List<Map<String, String>> wikiPages() {
        return wikiStore.pages().stream()
                .map(p -> Map.of(
                        "id", p.id(),
                        "type", p.type(),
                        "status", p.status(),
                        "verifiedBy", p.verifiedBy() == null ? "" : p.verifiedBy(),
                        "title", p.title()))
                .toList();
    }

    /**
     * 读一页原文（调试用，也方便将来做引用展示）。
     */
    @GetMapping("/wiki/page")
    public ResponseEntity<Map<String, Object>> wikiPage(@RequestParam String id) {
        return wikiStore.byId(id)
                .map(p -> ResponseEntity.ok(Map.<String, Object>of(
                        "id", p.id(),
                        "type", p.type(),
                        "status", p.status(),
                        "title", p.title(),
                        "sources", p.sources(),
                        "body", p.body())))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 流式问答接口（SSE）
     * <p>
     * TODO: 选页（WikiRouter）→ 拼提示词（PromptBuilder）→ DeepSeek 流式生成；
     * 工具调用（活动查询）在后续版本接入。当前返回占位信息，保证接口形状不变。
     */
    @PostMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter askStream(@RequestBody QuestionDto questionDto) {
        SseEmitter emitter = new SseEmitter(0L);
        String question = questionDto == null || questionDto.getQuestion() == null
                ? "" : questionDto.getQuestion().trim();

        if (question.isEmpty()) {
            return completeWithMessage(emitter, "[错误] 问题不能为空");
        }

        log.info("收到提问（生成链路尚未接入）：{}", question);
        return completeWithMessage(emitter,
                "[尚未接入] 知识库已加载 " + wikiStore.size() + " 页（快照 "
                        + wikiStore.snapshot().shortHash() + "），选页与生成待接入");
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
