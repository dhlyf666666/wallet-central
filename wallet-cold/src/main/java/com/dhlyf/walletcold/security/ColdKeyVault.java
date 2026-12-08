package com.dhlyf.walletcold.security;

import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.crypto.symmetric.AES;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 冷钱包内存主密钥保险箱：
 * 支持启动后由管理员通过接口或环境变量注入签名主密钥并仅驻留内存，用于加密存储/解密还原地址私钥。
 */
@Component
@Slf4j
public class ColdKeyVault {

    private static final String ENC_PREFIX = "AES:";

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
        log.info("冷钱包内存主密钥已就绪（SHA-256 派生 AES-256 密钥）");
    }

    public String encryptPrivateKey(String plainHexPrivateKey) {
        byte[] key = requireKey();
        String normalized = normalizeHexKey(plainHexPrivateKey);
        AES aes = new AES(key);
        return ENC_PREFIX + aes.encryptBase64(normalized, StandardCharsets.UTF_8);
    }

    public String decryptPrivateKey(String storedOrPlainKey) {
        if (!StringUtils.hasText(storedOrPlainKey)) {
            throw new IllegalArgumentException("Private key is empty");
        }
        String trimmed = storedOrPlainKey.trim();
        if (trimmed.startsWith(ENC_PREFIX)) {
            byte[] key = requireKey();
            AES aes = new AES(key);
            String plain = aes.decryptStr(trimmed.substring(ENC_PREFIX.length()), StandardCharsets.UTF_8);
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
