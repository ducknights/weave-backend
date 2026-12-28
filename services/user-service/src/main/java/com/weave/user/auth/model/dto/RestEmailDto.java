package com.weave.user.auth.model.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class RestEmailDto {
    private String email;
    private String token;
}
