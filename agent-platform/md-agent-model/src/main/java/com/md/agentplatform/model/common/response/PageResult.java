package com.md.agentplatform.model.common.response;

import java.util.List;

/** 管理列表统一分页响应。 */
public record PageResult<T>(
        List<T> items,
        long total,
        int page,
        int size) {

    public static <T> PageResult<T> of(List<T> items, long total, int page, int size) {
        return new PageResult<>(List.copyOf(items), total, page, size);
    }

    public static <T> PageResult<T> empty(int page, int size) {
        return new PageResult<>(List.of(), 0, page, size);
    }
}
