package com.military.intelligence.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ApiKeyFilterTest {
    @AfterEach
    void clearContext() { SecurityContextHolder.clearContext(); }

    @Test
    void validKeyEstablishesAuthenticationForAuthorizationThenRestoresContext() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/intelligence/investigations");
        request.addHeader("X-API-Key", "valid-test-key");
        var response = new MockHttpServletResponse();
        var invoked = new AtomicBoolean();
        new SecurityConfig.ApiKeyFilter("valid-test-key").doFilter(request, response, (req, res) -> {
            invoked.set(true);
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            assertNotNull(authentication);
            assertTrue(authentication.isAuthenticated());
            assertEquals("api-client", authentication.getName());
            assertNull(authentication.getCredentials());
        });
        assertTrue(invoked.get());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void wrongOrMissingKeyCannotReachApi() throws Exception {
        for (String key : new String[] { "", "wrong-key" }) {
            var request = new MockHttpServletRequest("GET", "/api/v1/intelligence/watches");
            if (!key.isEmpty()) request.addHeader("X-API-Key", key);
            var response = new MockHttpServletResponse();
            new SecurityConfig.ApiKeyFilter("valid-test-key").doFilter(request, response,
                (req, res) -> fail("Unauthenticated request reached API"));
            assertEquals(401, response.getStatus());
            assertEquals("{\"error\":\"unauthorized\"}", response.getContentAsString());
        }
    }

    @Test
    void blankOrMissingConfiguredKeyFailsClosedOnApiAndActuatorMetrics() throws Exception {
        String[] configuredKeys = new String[] { "", "   ", null };
        String[] protectedPaths = new String[] {
            "/api/v1/intelligence/watches",
            "/api/v1/intelligence/system/status",
            "/actuator/prometheus",
            "/actuator/metrics"
        };
        for (String configured : configuredKeys) {
            for (String path : protectedPaths) {
                for (boolean sendEmptyHeader : new boolean[] { false, true }) {
                    var request = new MockHttpServletRequest("GET", path);
                    if (sendEmptyHeader) {
                        request.addHeader("X-API-Key", "");
                    }
                    var response = new MockHttpServletResponse();
                    new SecurityConfig.ApiKeyFilter(configured).doFilter(request, response,
                        (req, res) -> fail("Blank APP_API_KEY allowed request to " + path));
                    assertEquals(401, response.getStatus(), "Expected 401 for path=" + path);
                    assertEquals("{\"error\":\"unauthorized\"}", response.getContentAsString());
                }
            }
        }
    }

    @Test
    void healthAndInfoProbesRemainAccessibleEvenWhenKeyUnsetOrSet() throws Exception {
        String[] configuredKeys = new String[] { "", "valid-test-key" };
        String[] publicPaths = new String[] {
            "/actuator/health",
            "/actuator/health/liveness",
            "/actuator/info",
            "/api/v1/health"
        };
        for (String configured : configuredKeys) {
            for (String path : publicPaths) {
                var request = new MockHttpServletRequest("GET", path);
                var invoked = new AtomicBoolean();
                new SecurityConfig.ApiKeyFilter(configured).doFilter(request, new MockHttpServletResponse(),
                    (req, res) -> invoked.set(true));
                assertTrue(invoked.get(), "Expected public probe accessible for path=" + path);
            }
        }
    }
}
