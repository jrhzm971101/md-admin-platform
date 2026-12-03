package com.md.dataplatform.server.controller;

import com.md.admin.common.core.api.R;
import com.md.dataplatform.model.rsp.ServiceInfoRsp;
import com.md.dataplatform.server.service.PlatformInfoService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台探活/自检入口。
 *
 * <p>网关 {@code /data/** → lb://data-platform} 不剥离前缀，故本平台所有接口都自带
 * {@code /data} 前缀：外部访问 {@code GET /data/ping}，直连服务同样是 {@code /data/ping}。
 */
@RestController
@RequestMapping("/data/ping")
public class PingController {

    private final PlatformInfoService platformInfoService;

    public PingController(PlatformInfoService platformInfoService) {
        this.platformInfoService = platformInfoService;
    }

    @GetMapping
    public R<ServiceInfoRsp> ping() {
        return R.ok(platformInfoService.info());
    }
}
