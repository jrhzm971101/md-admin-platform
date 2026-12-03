package com.md.dataplatform.server.service.impl;

import com.md.dataplatform.model.rsp.ServiceInfoRsp;
import com.md.dataplatform.server.config.DataPlatformProperties;
import com.md.dataplatform.server.service.PlatformInfoService;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
public class PlatformInfoServiceImpl implements PlatformInfoService {

    private final DataPlatformProperties properties;
    private final Environment environment;

    public PlatformInfoServiceImpl(DataPlatformProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public ServiceInfoRsp info() {
        String profile = String.join(",", environment.getActiveProfiles());
        return new ServiceInfoRsp(properties.getName(), properties.getSchema(),
                profile.isEmpty() ? "default" : profile, LocalDateTime.now());
    }
}
