package com.md.admin.common.web.page;

import lombok.Data;

/**
 * 分页请求基类
 */
@Data
public class PageReq {
    private Integer pageNum = 1;
    private Integer pageSize = 20;
}
