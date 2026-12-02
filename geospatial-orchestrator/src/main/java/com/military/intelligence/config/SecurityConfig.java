package com.military.intelligence.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.preauth.AbstractPreAuthenticatedProcessingFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * Fail-closed API authentication baseline.
 *
 * <p>{@code APP_API_KEY} must be configured to a non-blank secret. If unset or
 * blank, an {@code ERROR} is logged at startup and all {@code /api/**} and
 * restricted {@code /actuator/**} endpoints fail closed with HTTP {@code 401}.
 * Explicit health/info probes ({@code /actuator/health}, {@code /actuator/health/**},
 * {@code /actuator/info}, {@code /api/v1/health}) remain public.
 */
@Configuration
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Value("${APP_API_KEY:}")
    private String apiKey;

    // Single source of truth for CORS (controller @CrossOrigin annotations were
    // removed: a comma-joined placeholder resolves to one bogus origin and
    // silently overrides this config per-handler, rejecting every browser).
    @Value("${app.cors.allowed-origins:http://localhost:5173,http://localhost:4173,http://127.0.0.1:5173,http://127.0.0.1:4173}")
    private String allowedOrigins;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        if (apiKey == null || apiKey.isBlank()) {
            log.error("APP_API_KEY is unset or blank — failing closed; all /api/** and restricted /actuator/** requests will return 401.");
        }

        http
            .csrf(AbstractHttpConfigurer::disable)
            .cors(c -> c.configurationSource(corsSource()))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .addFilterBefore(new ApiKeyFilter(apiKey), AbstractPreAuthenticatedProcessingFilter.class)
            .authorizeHttpRequests(auth -> {
                auth.dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll();
                auth.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/api/v1/health").permitAll();
                auth.requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/intelligence/tiles/source/*").permitAll();
                auth.requestMatchers(org.springframework.http.HttpMethod.HEAD, "/api/v1/intelligence/tiles/source/*").permitAll();
                auth.requestMatchers("/actuator/**", "/api/**").authenticated();
                auth.anyRequest().authenticated();
            });
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsSource() {
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
            .map(String::trim).filter(s -> !s.isEmpty()).toList();
        CorsConfiguration cfg = new CorsConfiguration();
        cfg.setAllowedOrigins(origins);
        cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cfg.setAllowedHeaders(List.of("*"));
        cfg.setAllowCredentials(false);
        cfg.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cfg);
        return source;
    }

    /** Constant-time shared-secret filter; fails closed when configured key is blank. */
    static class ApiKeyFilter extends OncePerRequestFilter {
        private final String expected;

        ApiKeyFilter(String expected) {
            this.expected = expected == null ? "" : expected.trim();
        }

        // Async responses are authorized again by Spring Security. Re-establish
        // the API principal on redispatch using the original request header.
        @Override
        protected boolean shouldNotFilterAsyncDispatch() { return false; }

        private static boolean isPublicProbe(String path) {
            if (path == null) {
                return false;
            }
            return "/actuator/health".equals(path)
                || path.startsWith("/actuator/health/")
                || "/actuator/info".equals(path)
                || path.startsWith("/actuator/info/")
                || "/api/v1/health".equals(path);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res,
                                        FilterChain chain) throws ServletException, IOException {
            String path = req.getRequestURI();
            boolean tileSource = ("GET".equals(req.getMethod()) || "HEAD".equals(req.getMethod()))
                    && path != null && path.matches("/api/v1/intelligence/tiles/source/[a-f0-9-]{36}");
            if (isPublicProbe(path) || tileSource) {
                chain.doFilter(req, res);
                return;
            }
            boolean needsAuth = path != null && (
                "/api".equals(path)
                || path.startsWith("/api/")
                || "/actuator".equals(path)
                || path.startsWith("/actuator/")
            );
            if (!needsAuth) {
                chain.doFilter(req, res);
                return;
            }
            if (expected.isEmpty()) {
                res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                res.setContentType("application/json");
                res.getWriter().write("{\"error\":\"unauthorized\"}");
                return;
            }
            String got = req.getHeader("X-API-Key");
            if (got != null && java.security.MessageDigest.isEqual(
                    expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    got.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                var previousContext = SecurityContextHolder.getContext();
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    "api-client", null, List.of(new SimpleGrantedAuthority("ROLE_API"))));
                SecurityContextHolder.setContext(context);
                try {
                    chain.doFilter(req, res);
                } finally {
                    SecurityContextHolder.setContext(previousContext);
                }
            } else {
                res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                res.setContentType("application/json");
                res.getWriter().write("{\"error\":\"unauthorized\"}");
            }
        }
    }
}
