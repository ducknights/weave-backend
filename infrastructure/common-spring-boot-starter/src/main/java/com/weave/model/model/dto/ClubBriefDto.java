package com.weave.model.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClubBriefDto {
    /**
     * 社团ID
     */
    private Long id;
    /**
     * 社团名称
     */
    private String name;
    /**
     * 社团描述
     */
    private String description;
}
