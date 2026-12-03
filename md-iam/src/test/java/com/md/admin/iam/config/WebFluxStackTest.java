package com.md.admin.iam.config;

import com.md.admin.iam.IamApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class WebFluxStackTest {

    @Test
    void iamMustRunOnReactiveStack() {
        SpringApplication application = new SpringApplication(WebFluxStackTest.class);
        assertEquals(WebApplicationType.REACTIVE, application.getWebApplicationType());
        assertFalse(isPresent("org.springframework.web.servlet.DispatcherServlet"));
        assertFalse(isPresent("org.apache.catalina.startup.Tomcat"));
    }

    @Test
    void methodSecurityMustComeFromReactiveStarterOnly() {
        assertFalse(IamApplication.class.isAnnotationPresent(EnableMethodSecurity.class));
    }

    private static boolean isPresent(String className) {
        try {
            Class.forName(className, false, WebFluxStackTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
