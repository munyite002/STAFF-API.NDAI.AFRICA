package com.ndai.staff.common;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM for locked columns (statutory ids, payout details, TOTP secrets, change requests).
 * Stored as "k1:" + base64(iv | ciphertext): the key id travels with the value so keys can rotate.
 * DATA_ENCRYPTION_KEY is 32 random bytes, base64. Startup fails without it.
 */
@Component
public class FieldCrypto {

    private static final String KEY_ID = "k1";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile SecretKey key;

    // ponytail: one active key; rotation needs a key map by id and a re-encrypt job (PR-05).
    FieldCrypto(@Value("${app.data-encryption-key}") String base64Key) {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("DATA_ENCRYPTION_KEY must be base64");
        }
        if (raw.length != 32) throw new IllegalStateException("DATA_ENCRYPTION_KEY must be 32 bytes (base64 of 32 random bytes)");
        key = new SecretKeySpec(raw, "AES");
    }

    public static String encrypt(String plain) {
        if (plain == null) return null;
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, requireKey(), new GCMParameterSpec(128, iv));
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return KEY_ID + ":" + Base64.getEncoder().encodeToString(ByteBuffer.allocate(12 + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public static String decrypt(String stored) {
        if (stored == null) return null;
        if (!stored.startsWith(KEY_ID + ":")) throw new IllegalStateException("Unknown encryption key id");
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(KEY_ID.length() + 1));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, requireKey(), new GCMParameterSpec(128, all, 0, 12));
            return new String(cipher.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Decryption failed", e);
        }
    }

    /** Last four characters; values of four or fewer show nothing (PE-22). */
    public static String mask(String value) {
        if (value == null) return null;
        return value.length() <= 4 ? "****" : "****" + value.substring(value.length() - 4);
    }

    private static SecretKey requireKey() {
        if (key == null) throw new IllegalStateException("FieldCrypto not initialised");
        return key;
    }

    /** Put {@code @Convert(converter = FieldCrypto.Encrypted.class)} on a String column to encrypt it. */
    @Converter
    public static class Encrypted implements AttributeConverter<String, String> {
        @Override
        public String convertToDatabaseColumn(String attribute) {
            return encrypt(attribute);
        }

        @Override
        public String convertToEntityAttribute(String dbData) {
            return decrypt(dbData);
        }
    }
}
