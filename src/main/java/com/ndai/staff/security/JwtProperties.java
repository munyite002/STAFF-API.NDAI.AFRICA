package com.ndai.staff.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/** jwt.secret comes from JWT_SECRET; startup fails if it is missing or too short for HS256. */
@Validated
@ConfigurationProperties(prefix = "jwt")
public record JwtProperties(
        @NotBlank @Size(min = 32, message = "jwt.secret (JWT_SECRET) must be at least 32 characters") String secret,
        @NotBlank String issuer,
        Duration accessTokenTtl) {

    public JwtProperties {
        if (accessTokenTtl == null) {
            accessTokenTtl = Duration.ofHours(8);
        }
    }
}
