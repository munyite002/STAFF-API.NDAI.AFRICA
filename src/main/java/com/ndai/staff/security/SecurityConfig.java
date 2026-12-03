package com.ndai.staff.security;

import com.ndai.staff.auth.MembershipRepository;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtService jwtService, MembershipRepository memberships,
                                            com.ndai.staff.auth.AuthRecords.ApiKeyRepo apiKeys,
                                            com.ndai.staff.auth.AuthRecords.PrivacyAckRepo privacyAcks,
                                            com.ndai.staff.org.OrganizationRepository orgs,
                                            com.ndai.staff.common.RateLimiter rateLimiter) throws Exception {
        http
                // Stateless bearer tokens, no cookies: CSRF does not apply.
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .cors(cors -> {
                })
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> problem(res, 401, "UNAUTHENTICATED", "Sign in first"))
                        .accessDeniedHandler((req, res, ex) -> problem(res, 403, "FORBIDDEN", "You can't do that")))
                .authorizeHttpRequests(auth -> auth
                        // Auth endpoints check their own tokens; change-password and 2fa/disable need a signed-in user.
                        .requestMatchers("/api/v1/auth/**", "/api/v1/ical/**").permitAll()
                        // Careers website API and apply pages: no login; rate limits, captcha and tokens are checked per route.
                        .requestMatchers("/public/v1/**").permitAll()
                        .requestMatchers("/actuator/health", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error")
                        .permitAll()
                        .anyRequest().authenticated())
                .headers(h -> h.contentTypeOptions(c -> {
                }).frameOptions(fo -> fo.deny()))
                .addFilterBefore(new JwtAuthFilter(jwtService, memberships, apiKeys, privacyAcks, orgs, rateLimiter),
                        UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(@Value("${app.cors-origins}") String origins) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-CSRF", "X-Request-Id", "X-Api-Key"));
        config.setExposedHeaders(List.of("X-Request-Id", "Retry-After", "Content-Disposition"));
        config.setAllowCredentials(true); // the refresh cookie
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        // Careers: uploads, submits, status and offer actions come only from the staff portal's own pages
        // (add a custom apply domain such as https://jobs.example.com to CORS_ORIGINS). First match wins.
        CorsConfiguration apply = new CorsConfiguration();
        apply.setAllowedOrigins(config.getAllowedOrigins());
        apply.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        apply.setAllowedHeaders(List.of("Content-Type", "X-Request-Id"));
        for (String path : List.of("/public/v1/orgs/*/jobs/*/uploads", "/public/v1/orgs/*/jobs/*/applications",
                "/public/v1/applications/**", "/public/v1/offers/**", "/public/v1/talent-pool/**")) {
            source.registerCorsConfiguration(path, apply);
        }
        // Job listings are public data: any website may read them.
        CorsConfiguration read = new CorsConfiguration();
        read.setAllowedOrigins(List.of("*"));
        read.setAllowedMethods(List.of("GET", "OPTIONS"));
        read.setExposedHeaders(List.of("ETag", "Retry-After"));
        source.registerCorsConfiguration("/public/v1/**", read);
        return source;
    }

    private static void problem(HttpServletResponse res, int status, String code, String detail) throws IOException {
        res.setStatus(status);
        res.setContentType("application/problem+json");
        res.getWriter().write("{\"type\":\"about:blank\",\"status\":" + status + ",\"code\":\"" + code
                + "\",\"detail\":\"" + detail + "\"}");
    }
}
