package com.weave.post.model.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 草稿请求 DTO
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class DraftDto {
    private Long clubId;
    @NotBlank(message = "草稿标题不能为空")
    private String title;
    private String content;
    /**
     * 资源 Key 列表。
     * <p>
     * 前端历史上一直发 {@code resourcesPath}，而这里字段名是 {@code resPath}；
     * 用 {@code @JsonAlias} 同时接受两种名字，避免资源列表被 Jackson 静默忽略。
     */
    @JsonAlias("resourcesPath")
    private List<String> resPath;
}
