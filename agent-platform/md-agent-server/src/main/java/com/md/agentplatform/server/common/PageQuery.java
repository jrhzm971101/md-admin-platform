package com.md.agentplatform.server.common;

/** 列表分页参数：页面从 1 开始，默认每页 10 条。 */
public record PageQuery(int page, int size, int offset) {

    public static final int DEFAULT_SIZE = 10;
    public static final int MAX_SIZE = 100;

    public static PageQuery of(Integer page, Integer size) {
        int safePage = page == null || page < 1 ? 1 : page;
        int safeSize = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        long rawOffset = (long) (safePage - 1) * safeSize;
        int safeOffset = rawOffset > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rawOffset;
        return new PageQuery(safePage, safeSize, safeOffset);
    }
}
