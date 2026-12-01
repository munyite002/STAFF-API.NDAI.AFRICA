package com.ndai.staff.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

/**
 * HS256 tokens. sub = user id, mid = membership id (fixes the active org), typ = access | 2fa | setup.
 * Only access tokens authenticate API calls; 2fa and setup tokens open the 2FA endpoints only (AU-08).
 */
@Service
public class JwtService {

    public static final String ACCESS = "access";
    public static final String CHALLENGE = "2fa";
    public static final String SETUP = "setup";
    static final String CLAIM_MEMBERSHIP = "mid";
    static final String CLAIM_TYPE = "typ";

    private final JwtProperties properties;
    private final SecretKey key;

    public JwtService(JwtProperties properties) {
        this.properties = properties;
        this.key = Keys.hmacShaKeyFor(properties.secret().getBytes(StandardCharsets.UTF_8));
    }

    public String issue(UUID userId, UUID membershipId) {
        return issue(userId, membershipId, ACCESS, properties.accessTokenTtl());
    }

    public String issue(UUID userId, UUID membershipId, String type, Duration ttl) {
        Instant now = Instant.now();
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(userId.toString())
                .issuer(properties.issuer())
                .claim(CLAIM_MEMBERSHIP, membershipId.toString())
                .claim(CLAIM_TYPE, type)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(key)
                .compact();
    }

    public long ttlSeconds() {
        return properties.accessTokenTtl().toSeconds();
    }

    /** Claims of a valid token of this type; empty when malformed, expired, foreign or the wrong type. */
    public Optional<Claims> verify(String token, String type) {
        try {
            Claims c = Jwts.parser().verifyWith(key).requireIssuer(properties.issuer()).build()
                    .parseSignedClaims(token).getPayload();
            return type.equals(c.get(CLAIM_TYPE, String.class)) ? Optional.of(c) : Optional.empty();
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public static UUID membershipId(Claims c) {
        return UUID.fromString(c.get(CLAIM_MEMBERSHIP, String.class));
    }
}
