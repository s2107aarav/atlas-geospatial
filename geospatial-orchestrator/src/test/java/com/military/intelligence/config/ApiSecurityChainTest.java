package com.military.intelligence.config;

import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class ApiSecurityChainTest {
    @Configuration
    @EnableWebSecurity
    @EnableWebMvc
    static class TestWebConfig {
        @Bean ProbeController probeController() { return new ProbeController(); }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/api/probe") String probe() { return "ok"; }
        @GetMapping("/api/v1/intelligence/system/status") String status() { return "ok"; }
        @GetMapping("/api/v1/health") String apiHealth() { return "ok"; }
        @GetMapping("/actuator/health") String actuatorHealth() { return "ok"; }
        @GetMapping("/actuator/info") String actuatorInfo() { return "ok"; }
        @GetMapping("/actuator/prometheus") String prometheus() { return "ok"; }
        @GetMapping("/api/async-probe") Callable<String> asyncProbe() { return () -> "ok"; }
    }

    @Test
    void lockedApiAuthorizesValidKeyIncludingAsyncRedispatch() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of("APP_API_KEY", "test-key")));
            context.register(TestWebConfig.class, SecurityConfig.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
            assertEquals(401, mvc.perform(get("/api/probe")).andReturn().getResponse().getStatus());
            assertEquals(401, mvc.perform(get("/api/v1/intelligence/system/status")).andReturn().getResponse().getStatus());
            assertEquals(401, mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getStatus());
            assertEquals(200, mvc.perform(get("/api/probe").header("X-API-Key", "test-key")).andReturn().getResponse().getStatus());
            assertEquals(200, mvc.perform(get("/actuator/health")).andReturn().getResponse().getStatus());
            assertEquals(200, mvc.perform(get("/api/v1/health")).andReturn().getResponse().getStatus());
            var async = mvc.perform(get("/api/async-probe").header("X-API-Key", "test-key")).andReturn();
            async.getAsyncResult(5000);
            assertEquals(200, mvc.perform(asyncDispatch(async)).andReturn().getResponse().getStatus());
        }
    }

    @Test
    void blankOrMissingApiKeyFailsClosedAcrossSecurityChain() throws Exception {
        for (Map<String, Object> envProps : new Map[] { Map.of("APP_API_KEY", ""), Map.of() }) {
            try (var context = new AnnotationConfigWebApplicationContext()) {
                context.setServletContext(new MockServletContext());
                if (!envProps.isEmpty()) {
                    context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", envProps));
                }
                context.register(TestWebConfig.class, SecurityConfig.class);
                context.refresh();
                var mvc = MockMvcBuilders.webAppContextSetup(context)
                    .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
                assertEquals(401, mvc.perform(get("/api/probe")).andReturn().getResponse().getStatus());
                assertEquals(401, mvc.perform(get("/api/probe").header("X-API-Key", "")).andReturn().getResponse().getStatus());
                assertEquals(401, mvc.perform(get("/api/v1/intelligence/system/status")).andReturn().getResponse().getStatus());
                assertEquals(401, mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getStatus());
                assertEquals(200, mvc.perform(get("/actuator/health")).andReturn().getResponse().getStatus());
                assertEquals(200, mvc.perform(get("/actuator/info")).andReturn().getResponse().getStatus());
                assertEquals(200, mvc.perform(get("/api/v1/health")).andReturn().getResponse().getStatus());
            }
        }
    }
}
