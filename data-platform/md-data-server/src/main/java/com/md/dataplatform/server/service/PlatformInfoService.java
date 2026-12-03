package com.md.dataplatform.server.service;

import com.md.dataplatform.model.rsp.ServiceInfoRsp;

/**
 * 平台自检信息查询。
 */
public interface PlatformInfoService {

    /** 返回平台名、归属库、生效 profile 与服务端时间。 */
    ServiceInfoRsp info();
}
