package com.weave.post.model.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("DraftDto 资源字段兼容：resourcesPath（前端历史字段）与 resPath（后端字段）")
class DraftDtoJsonTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("前端发送 resourcesPath 时能反序列化到 resPath，不再被静默忽略")
    void shouldAcceptFrontendResourcesPathAlias() throws Exception {
        DraftDto dto = objectMapper.readValue(
                "{\"title\":\"标题\",\"content\":\"正文\",\"resourcesPath\":[\"res/7/202612/a.jpg\",\"res/7/202612/b.png\"]}",
                DraftDto.class);

        assertEquals(List.of("res/7/202612/a.jpg", "res/7/202612/b.png"), dto.getResPath());
    }

    @Test
    @DisplayName("原有 resPath 字段仍然可用")
    void shouldStillAcceptResPath() throws Exception {
        DraftDto dto = objectMapper.readValue(
                "{\"title\":\"标题\",\"resPath\":[\"res/7/202612/a.jpg\"]}",
                DraftDto.class);

        assertEquals(List.of("res/7/202612/a.jpg"), dto.getResPath());
    }
}
