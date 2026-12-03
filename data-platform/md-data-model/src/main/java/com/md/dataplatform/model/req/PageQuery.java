package com.md.dataplatform.model.req;

import lombok.Data;

import java.io.Serializable;

/**
 * 分页查询请求基类（各查询条件 DTO 继承本类）。
 */
@Data
public class PageQuery implements Serializable {

    /** 页码，从 1 开始。 */
    private Integer pageNum = 1;

    /** 每页条数。 */
    private Integer pageSize = 20;

    /** 关键字模糊匹配（按各接口语义解释，可为空）。 */
    private String keyword;

    /** 归一化页码，至少为 1。 */
    public int normalizedPageNum() {
        return pageNum == null || pageNum < 1 ? 1 : pageNum;
    }

    /** 归一化每页条数，限制在 1~200。 */
    public int normalizedPageSize() {
        if (pageSize == null || pageSize < 1) {
            return 20;
        }
        return Math.min(pageSize, 200);
    }
}
