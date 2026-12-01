package com.ndai.staff.auth;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.auth.AuthRecords.ApiKey;
import com.ndai.staff.auth.AuthRecords.ApiKeyRepo;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** API keys for biometric device collectors (OR-08). The key is shown once; only its hash is kept. */
@Tag(name = "api-keys")
@RestController
@RequestMapping("/api/v1/api-keys")
@PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
class ApiKeyController {

    record KeyInput(@NotBlank @Size(max = 80) String name) {
    }

    record KeyResponse(UUID id, String name, String prefix, String scopes, Instant lastUsedAt, Instant revokedAt, Instant createdAt) {
    }

    /** key is present only in the response that creates or rotates it. */
    record NewKey(KeyResponse info, String key) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiKeyRepo keys;
    private final AuditService audit;

    ApiKeyController(ApiKeyRepo keys, AuditService audit) {
        this.keys = keys;
        this.audit = audit;
    }

    @GetMapping
    @Transactional(readOnly = true)
    List<KeyResponse> list() {
        return keys.findAllByOrderByCreatedAtDesc().stream().map(ApiKeyController::info).toList();
    }

    @Operation(summary = "Create a key for a device collector (scope attendance:write). Send it as header X-Api-Key")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    NewKey create(@Valid @RequestBody KeyInput in) {
        ApiKey k = new ApiKey();
        k.name = in.name().trim();
        String key = fill(k);
        keys.save(k);
        audit.record("api_key.create", "api_key", k.getId(), k.prefix);
        return new NewKey(info(k), key);
    }

    @Operation(summary = "Replace the secret; the old one stops working at once")
    @PostMapping("/{id}/rotate")
    @Transactional
    NewKey rotate(@PathVariable UUID id) {
        ApiKey k = TenantEntity.owned(keys.findById(id), "API key");
        if (k.revokedAt != null) throw ApiException.conflict("INVALID_TRANSITION", "This key is revoked");
        String key = fill(k);
        audit.record("api_key.rotate", "api_key", k.getId(), k.prefix);
        return new NewKey(info(k), key);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void revoke(@PathVariable UUID id) {
        ApiKey k = TenantEntity.owned(keys.findById(id), "API key");
        k.revokedAt = Instant.now();
        audit.record("api_key.revoke", "api_key", k.getId(), k.prefix);
    }

    /** nsk_ + 64 hex characters (32 random bytes); prefix is "nsk_" + the first 8. */
    private static String fill(ApiKey k) {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String key = "nsk_" + HexFormat.of().formatHex(raw);
        k.prefix = key.substring(0, 12);
        k.keyHash = AuthService.sha256(key);
        return key;
    }

    private static KeyResponse info(ApiKey k) {
        return new KeyResponse(k.getId(), k.name, k.prefix, k.scopes, k.lastUsedAt, k.revokedAt, k.createdAt);
    }
}
