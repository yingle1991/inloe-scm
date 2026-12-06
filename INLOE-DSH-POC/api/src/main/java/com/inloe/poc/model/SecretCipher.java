package com.inloe.poc.model;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 模型 API Key 的对称加密：AES-256-GCM，密钥由 INLOE_SECRET_KEY 经 SHA-256 派生。
 * 密文格式 v1.<iv>.<cipher>（Base64URL 无填充），密钥本身只从环境变量读取，不落库、不进日志。
 */
@Component
public class SecretCipher {

    private static final String PREFIX = "v1";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    @Autowired
    public SecretCipher(Environment env) {
        this(env.getProperty("INLOE_SECRET_KEY"));
    }

    SecretCipher(String secret) {
        this.key = derive(secret);
    }

    public static SecretCipher of(String secret) {
        return new SecretCipher(secret);
    }

    public boolean configured() {
        return key != null;
    }

    public String encrypt(String plain) {
        if (!configured()) {
            throw new ModelProviderException("MODEL_SECRET_KEY_MISSING", HttpStatus.SERVICE_UNAVAILABLE,
                    "未配置 INLOE_SECRET_KEY，无法加密保存 API Key");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + "." + b64(iv) + "." + b64(encrypted);
        } catch (GeneralSecurityException e) {
            throw new ModelProviderException("MODEL_SECRET_ENCRYPT_FAILED", HttpStatus.INTERNAL_SERVER_ERROR,
                    "API Key 加密失败");
        }
    }

    public String decrypt(String sealed) {
        if (!configured()) {
            throw new ModelProviderException("MODEL_SECRET_KEY_MISSING", HttpStatus.SERVICE_UNAVAILABLE,
                    "未配置 INLOE_SECRET_KEY，无法读取已保存的 API Key");
        }
        String[] parts = sealed == null ? new String[0] : sealed.split("\\.");
        if (parts.length != 3 || !PREFIX.equals(parts[0])) {
            throw new ModelProviderException("MODEL_SECRET_INVALID", HttpStatus.INTERNAL_SERVER_ERROR,
                    "API Key 密文格式不正确，请重新保存该服务商");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key,
                    new GCMParameterSpec(TAG_BITS, Base64.getUrlDecoder().decode(parts[1])));
            return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[2])), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new ModelProviderException("MODEL_SECRET_INVALID", HttpStatus.INTERNAL_SERVER_ERROR,
                    "API Key 解密失败（INLOE_SECRET_KEY 可能已变更），请重新保存该服务商");
        }
    }

    private static SecretKeySpec derive(String secret) {
        if (secret == null || secret.isBlank()) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
