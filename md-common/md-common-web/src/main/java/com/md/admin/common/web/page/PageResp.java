package com.md.admin.common.web.page;

import lombok.Data;
import java.util.List;

/**
 * 分页响应基类
 */
@Data
public class PageResp<T> {
    private Long total;
    private Integer pageNum;
    private Integer pageSize;
    private List<T> list;

    public static <T> PageResp<T> of(Long total, Integer pageNum, Integer pageSize, List<T> list) {
        PageResp<T> resp = new PageResp<>();
        resp.setTotal(total);
        resp.setPageNum(pageNum);
        resp.setPageSize(pageSize);
        resp.setList(list);
        return resp;
    }
}
