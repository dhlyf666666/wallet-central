package com.dhlyf.walletcold.multisig;

import cn.hutool.crypto.digest.DigestUtil;
import org.bouncycastle.util.encoders.Hex;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 有限域 GF(2^8) (不可约多项式 x^8 + x^4 + x^3 + x + 1, 0x11B) Shamir's Secret Sharing (SSS) 门限秘密分片算法：
 * 用于将冷钱包主口令或 512-bit 主种子拆分为 N 份独立保管人分片，任意 M 份可在内存中经拉格朗日插值无损还原，少于 M 份信息熵零泄露。
 * 分片编码格式：SSS1-{M}-{N}-{X}-{HEX_PAYLOAD}-{4B_SHA256_CHECKSUM}
 */
public final class ShamirSecretSharing {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String PREFIX = "SSS1";

    private ShamirSecretSharing() {
    }

    public static List<String> split(byte[] secret, int thresholdM, int totalSharesN) {
        if (secret == null || secret.length == 0) {
            throw new IllegalArgumentException("Secret must not be empty");
        }
        if (thresholdM < 2 || totalSharesN < thresholdM || totalSharesN > 255) {
            throw new IllegalArgumentException("Invalid Shamir M-of-N parameters: " + thresholdM + "-of-" + totalSharesN);
        }

        byte[][] shareBytes = new byte[totalSharesN][secret.length];
        byte[] coeffs = new byte[thresholdM];
        try {
            for (int byteIdx = 0; byteIdx < secret.length; byteIdx++) {
                SECURE_RANDOM.nextBytes(coeffs);
                coeffs[0] = secret[byteIdx];
                for (int i = 0; i < totalSharesN; i++) {
                    int x = i + 1;
                    shareBytes[i][byteIdx] = evalPolynomialGf256(coeffs, x);
                }
            }

            List<String> out = new ArrayList<>(totalSharesN);
            for (int i = 0; i < totalSharesN; i++) {
                int x = i + 1;
                String hexData = Hex.toHexString(shareBytes[i]);
                String headerAndPayload = PREFIX + "-" + thresholdM + "-" + totalSharesN + "-" + x + "-" + hexData;
                String checksum = DigestUtil.sha256Hex(headerAndPayload).substring(0, 8);
                out.add(headerAndPayload + "-" + checksum);
                Arrays.fill(shareBytes[i], (byte) 0);
            }
            return out;
        } finally {
            Arrays.fill(coeffs, (byte) 0);
        }
    }

    public static byte[] combine(List<String> encodedShares) {
        if (encodedShares == null || encodedShares.size() < 2) {
            throw new IllegalArgumentException("At least 2 Shamir shares are required");
        }

        int expectedM = -1;
        int expectedLen = -1;
        List<Integer> xs = new ArrayList<>();
        List<byte[]> ys = new ArrayList<>();
        Set<Integer> seenX = new HashSet<>();

        try {
            for (String raw : encodedShares) {
                ParsedShare ps = parseAndVerifyShare(raw);
                if (expectedM == -1) {
                    expectedM = ps.m;
                    expectedLen = ps.payload.length;
                } else {
                    if (ps.m != expectedM || ps.payload.length != expectedLen) {
                        throw new SecurityException("Inconsistent Shamir share metadata or length");
                    }
                }
                if (seenX.add(ps.x)) {
                    xs.add(ps.x);
                    ys.add(ps.payload);
                } else {
                    Arrays.fill(ps.payload, (byte) 0);
                }
            }

            if (xs.size() < expectedM) {
                throw new SecurityException("Insufficient distinct Shamir shares: have " + xs.size() + ", need " + expectedM);
            }

            int k = expectedM;
            byte[] secret = new byte[expectedLen];
            for (int byteIdx = 0; byteIdx < expectedLen; byteIdx++) {
                int acc = 0;
                for (int i = 0; i < k; i++) {
                    int xi = xs.get(i);
                    int yi = ys.get(i)[byteIdx] & 0xFF;
                    // Lagrange basis polynomial L_i(0) = prod_{j != i} (0 - x_j) / (x_i - x_j) in GF(2^8)
                    int num = 1;
                    int den = 1;
                    for (int j = 0; j < k; j++) {
                        if (i == j) {
                            continue;
                        }
                        int xj = xs.get(j);
                        num = gfMul(num, xj);         // -x_j == x_j in characteristic 2
                        den = gfMul(den, xi ^ xj);    // x_i - x_j == x_i XOR x_j
                    }
                    int basis = gfMul(num, gfInv(den));
                    acc ^= gfMul(yi, basis);
                }
                secret[byteIdx] = (byte) acc;
            }
            return secret;
        } finally {
            for (byte[] y : ys) {
                Arrays.fill(y, (byte) 0);
            }
        }
    }

    public static ParsedShare parseAndVerifyShare(String rawShare) {
        if (rawShare == null || rawShare.isBlank()) {
            throw new SecurityException("Empty Shamir share");
        }
        String trimmed = rawShare.trim();
        String[] parts = trimmed.split("-");
        if (parts.length != 6 || !PREFIX.equals(parts[0])) {
            throw new SecurityException("Malformed Shamir share format");
        }
        String withoutChecksum = String.join("-", Arrays.copyOf(parts, 5));
        String expectedChecksum = DigestUtil.sha256Hex(withoutChecksum).substring(0, 8);
        if (!MessageDigest.isEqual(
                expectedChecksum.getBytes(),
                parts[5].toLowerCase().getBytes())) {
            throw new SecurityException("Shamir share checksum verification failed");
        }
        int m = Integer.parseInt(parts[1]);
        int n = Integer.parseInt(parts[2]);
        int x = Integer.parseInt(parts[3]);
        if (x < 1 || x > 255 || m < 2 || m > n) {
            throw new SecurityException("Invalid Shamir share coordinates");
        }
        return new ParsedShare(m, n, x, Hex.decode(parts[4]));
    }

    private static byte evalPolynomialGf256(byte[] coeffs, int x) {
        int result = 0;
        for (int i = coeffs.length - 1; i >= 0; i--) {
            result = gfMul(result, x) ^ (coeffs[i] & 0xFF);
        }
        return (byte) result;
    }

    private static int gfMul(int a, int b) {
        int p = 0;
        int aa = a & 0xFF;
        int bb = b & 0xFF;
        for (int i = 0; i < 8; i++) {
            if ((bb & 1) != 0) {
                p ^= aa;
            }
            boolean hiBit = (aa & 0x80) != 0;
            aa = (aa << 1) & 0xFF;
            if (hiBit) {
                aa ^= 0x1B; // x^8 + x^4 + x^3 + x + 1
            }
            bb >>>= 1;
        }
        return p & 0xFF;
    }

    private static int gfInv(int a) {
        if ((a & 0xFF) == 0) {
            throw new ArithmeticException("GF(256) division by zero");
        }
        // Fermat's Little Theorem in GF(2^8): a^(254) = a^(-1)
        int res = 1;
        int base = a & 0xFF;
        int exp = 254;
        while (exp > 0) {
            if ((exp & 1) != 0) {
                res = gfMul(res, base);
            }
            base = gfMul(base, base);
            exp >>>= 1;
        }
        return res;
    }

    public record ParsedShare(int m, int n, int x, byte[] payload) {
    }
}
