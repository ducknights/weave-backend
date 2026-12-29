package com.weave.model.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CursorPageDto<T, C> {
    /**
     * 分页数据
     */
    private List<T> items;
    /**
     下一页游标
     */
    @JsonSerialize(using = ToStringSerializer.class)
    private C nextCursorId;
    /**
     * 是否有下一页
     */
    private boolean hasNext;
}
