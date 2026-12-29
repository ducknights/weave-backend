package com.weave.model.model.dto;

import lombok.Builder;
import lombok.Data;

@Builder
@Data
public class SearchDocumentDto {
    /**
     * 帖子ID
     */
    private Long id;
    /**
     * 标题
     */
    private String title;
    /**
     * 内容
     */
    private String content;
}
