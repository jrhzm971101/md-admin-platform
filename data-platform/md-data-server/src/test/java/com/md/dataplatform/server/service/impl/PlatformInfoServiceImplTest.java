package com.md.dataplatform.server.service.impl;

import com.md.dataplatform.model.rsp.ServiceInfoRsp;
import com.md.dataplatform.server.config.DataPlatformProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class PlatformInfoServiceImplTest {

    @Test
    void infoCarriesNameAndSchemaFromProperties() {
        DataPlatformProperties properties = new DataPlatformProperties();
        properties.setName("数据平台");
        properties.setSchema("md-data-platform");

        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("test");

        ServiceInfoRsp rsp = new PlatformInfoServiceImpl(properties, environment).info();

        assertThat(rsp.name()).isEqualTo("数据平台");
        assertThat(rsp.schema()).isEqualTo("md-data-platform");
        assertThat(rsp.profile()).isEqualTo("test");
        assertThat(rsp.time()).isNotNull();
    }

    @Test
    void infoFallsBackToDefaultProfileWhenNoneActive() {
        MockEnvironment environment = new MockEnvironment();

        ServiceInfoRsp rsp = new PlatformInfoServiceImpl(new DataPlatformProperties(), environment).info();

        assertThat(rsp.profile()).isEqualTo("default");
    }
}
