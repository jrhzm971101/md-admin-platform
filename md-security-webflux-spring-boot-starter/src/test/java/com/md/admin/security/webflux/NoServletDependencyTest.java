package com.md.admin.security.webflux;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

class NoServletDependencyTest {

    @Test
    void starterMustNotExposeServletMvcOrTomcat() {
        assertFalse(isPresent("org.springframework.web.servlet.DispatcherServlet"));
        assertFalse(isPresent("org.apache.catalina.startup.Tomcat"));
    }

    private static boolean isPresent(String className) {
        try {
            Class.forName(className, false, NoServletDependencyTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
