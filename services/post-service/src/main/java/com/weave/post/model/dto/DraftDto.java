package com.weave.post.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
    @NotNull(message = "社团 ID 不能为空")
    private Long clubId;
    @NotBlank(message = "草稿标题不能为空")
    private String title;
    private String content;
    private List<String> resPath;
}
