package com.dhlyf.walletcold.security;

import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.crypto.symmetric.AES;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 冷钱包内存主密钥保险箱：
 * 采用带随机 96-bit IV 与 128-bit 认证标签的 AES-256-GCM 认证加密保护私钥，并向下兼容历史 AES: 密文解密。
 */
@Component
@Slf4j
public class ColdKeyVault {

    private static final String GCM_PREFIX = "AESGCM:";
    private static final String LEGACY_ENC_PREFIX = "AES:";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    @Value("${cold.master-secret:wallet-central-cold-dev-master-key}")
    private String initialSecret;

    private final AtomicReference<byte[]> masterKeyRef = new AtomicReference<>();

    @PostConstruct
    public void init() {
        if (StringUtils.hasText(initialSecret)) {
            unlock(initialSecret);
        }
    }

    public void unlock(String passphrase) {
        if (!StringUtils.hasText(passphrase)) {
            throw new IllegalArgumentException("Master secret passphrase must not be empty");
        }
        byte[] keyBytes = DigestUtil.sha256(passphrase.trim().getBytes(StandardCharsets.UTF_8));
        masterKeyRef.set(keyBytes);
        log.info("冷钱包内存主密钥已就绪（SHA-256 派生 AES-256-GCM 认证密钥）");
    }

    public String encryptPrivateKey(String plainHexPrivateKey) {
        byte[] key = requireKey();
        String normalized = normalizeHexKey(plainHexPrivateKey);
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherAndTag = cipher.doFinal(normalized.getBytes(StandardCharsets.UTF_8));

            byte[] combined = new byte[iv.length + cipherAndTag.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherAndTag, 0, combined, iv.length, cipherAndTag.length);
            return GCM_PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("AES-256-GCM encryption failed", e);
        }
    }

    public String decryptPrivateKey(String storedOrPlainKey) {
        if (!StringUtils.hasText(storedOrPlainKey)) {
            throw new IllegalArgumentException("Private key is empty");
        }
        String trimmed = storedOrPlainKey.trim();
        if (trimmed.startsWith(GCM_PREFIX)) {
            byte[] key = requireKey();
            try {
                byte[] combined = Base64.getDecoder().decode(trimmed.substring(GCM_PREFIX.length()));
                if (combined.length <= GCM_IV_BYTES + 16) {
                    throw new SecurityException("Malformed AES-256-GCM ciphertext");
                }
                byte[] iv = Arrays.copyOfRange(combined, 0, GCM_IV_BYTES);
                byte[] cipherAndTag = Arrays.copyOfRange(combined, GCM_IV_BYTES, combined.length);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
                String plain = new String(cipher.doFinal(cipherAndTag), StandardCharsets.UTF_8);
                return normalizeHexKey(plain);
            } catch (Exception e) {
                throw new SecurityException("AES-256-GCM authentication or decryption failed", e);
            }
        }
        if (trimmed.startsWith(LEGACY_ENC_PREFIX)) {
            byte[] key = requireKey();
            AES aes = new AES(key);
            String plain = aes.decryptStr(trimmed.substring(LEGACY_ENC_PREFIX.length()), StandardCharsets.UTF_8);
            return normalizeHexKey(plain);
        }
        return normalizeHexKey(trimmed);
    }

    private byte[] requireKey() {
        byte[] key = masterKeyRef.get();
        if (key == null) {
            throw new IllegalStateException("ColdKeyVault 尚未解锁，请先注入内存主密钥");
        }
        return key;
    }

    private static String normalizeHexKey(String hex) {
        String s = hex.trim();
        if (s.startsWith("0x") || s.startsWith("0X")) {
            return s.substring(2);
        }
        return s;
    }
}
