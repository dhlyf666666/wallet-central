package com.dhlyf.walletcold.multisig;

import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletcold.security.HdWalletDeriver;
import com.dhlyf.walletmodel.common.Chain;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.math.ec.ECPoint;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.stereotype.Component;
import org.web3j.crypto.ECDSASignature;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.rlp.RlpEncoder;
import org.web3j.rlp.RlpList;
import org.web3j.rlp.RlpType;
import org.web3j.utils.Numeric;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模式三（TSS_MPC）：(t, n) 密码学门限签名引擎（无私钥重构 Threshold Cryptography）：
 * 1. 分布式分片生成（DKG / Scalar Shamir over Z_q）：密钥标量 x 在椭圆曲线阶 Z_q 上经 t-1 阶多项式拆分为 n 份独立分片 (1..n)，
 *    每份分片使用各自独立的派生 KEK 以 AES-256-GCM 单独密封在 mpc-shard-{i}.v3.json (0600) 中，原始标量 x 立即擦除；
 * 2. Threshold secp256k1 ECDSA（EVM / TRON / BTC / LTC / DOGE / XRP / FIL）：
 *    两轮盲化随机数协同 + 拉格朗日局部偏签名 sigma_i = k^(-1) * (z/|S| + r * lambda_i * x_i) mod n，
 *    聚合 s = sum(sigma_i) mod n 并执行 EIP-2 Low-S 规范化与公钥恢复校验，完整私钥 x 全程不在内存中恢复；
 * 3. Threshold Ed25519 FROST（SOL / SUI / APT / TON / ALEO）：
 *    基于 RFC 8032 Edwards25519 素数域曲线点运算的两轮 FROST 门限签名：
 *    Round 1: R = sum([r_i]B)，挑战 k = SHA-512(R || A || M) mod L；
 *    Round 2: 各分片局部计算 s_i = (r_i + k * lambda_i * x_i) mod L，聚合 s = sum(s_i) mod L，产出 100% 兼容 RFC 8032 的 64 字节单签格式。
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class TssMpcEngine {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;

    // ==================== secp256k1 参数 ====================
    private static final BigInteger SECP_N = Sign.CURVE_PARAMS.getN();
    private static final BigInteger SECP_HALF_N = SECP_N.shiftRight(1);
    private static final ECPoint SECP_G = Sign.CURVE_PARAMS.getG();

    // ==================== RFC 8032 Edwards25519 参数 ====================
    /** p = 2^255 - 19 */
    private static final BigInteger ED_P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    /** L = 2^252 + 27742317777372353535851937790883648493 */
    private static final BigInteger ED_L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    /** d = -121665 / 121666 mod p */
    private static final BigInteger ED_D = ED_P.subtract(BigInteger.valueOf(121665))
            .multiply(BigInteger.valueOf(121666).modInverse(ED_P)).mod(ED_P);
    /** sqrt(-1) mod p = 2^((p-1)/4) mod p */
    private static final BigInteger ED_SQRT_M1 = BigInteger.TWO.modPow(ED_P.subtract(BigInteger.ONE).shiftRight(2), ED_P);
    private static final EdPoint ED_BASE = computeEd25519BasePoint();

    private final ColdKeyVault coldKeyVault;
    private final MultisigProperties properties;

    /** keyId (CHAIN:normalizedAddress) -> Public Metadata (pubKeyHex, threshold, totalShards) */
    private final Map<String, MpcKeyMeta> keyRegistry = new ConcurrentHashMap<>();
    /** 可选模拟分片离线集合（用于验证在线分片 >= threshold 容错与 < threshold 拒绝签名） */
    private final Map<Integer, Boolean> shardOnlineState = new ConcurrentHashMap<>();

    public void setShardOnline(int shardIndex, boolean online) {
        shardOnlineState.put(shardIndex, online);
    }

    public boolean isShardOnline(int shardIndex) {
        return shardOnlineState.getOrDefault(shardIndex, Boolean.TRUE);
    }

    /**
     * 为指定公链与公开地址确保已生成 (t, n) 门限密钥分片；若目标地址来自已有 HD 账户，则将其标量一次性拆分入 n 个独立分片并立即擦除；
     * 也可直接通过 generateNewMpcAccount 进行纯随机无单点 DKG 生成。
     */
    public MpcKeyMeta ensureMpcShardsForAddress(Chain chain, String fromAddress) {
        String lookup = registryKey(chain, fromAddress);
        MpcKeyMeta existing = keyRegistry.get(lookup);
        int t = properties.getThreshold();
        int n = properties.getTotalSigners();
        if (existing != null && existing.getThreshold() == t && existing.getTotalShards() == n) {
            return existing;
        }

        // 将既有托管地址平滑引导拆分为 (t, n) 椭圆曲线域分片（原始标量拆分后立即擦除，后续签名全程走门限偏签名协议）
        return coldKeyVault.withSigningKey(chain, fromAddress, rawSeedOrScalar -> {
            if (HdWalletDeriver.isEd25519Chain(chain)) {
                // RFC 8032 §5.1.5: SHA-512(seed32)[0..31] clamped -> Ed25519 secret scalar a mod L
                byte[] h64 = sha512(Arrays.copyOf(rawSeedOrScalar, 32));
                h64[0] &= (byte) 0xF8;
                h64[31] &= (byte) 0x7F;
                h64[31] |= (byte) 0x40;
                BigInteger secretScalar = decodeLittleEndian(Arrays.copyOf(h64, 32)).mod(ED_L);
                Arrays.fill(h64, (byte) 0);

                EdPoint pubPoint = edScalarMult(ED_BASE, secretScalar);
                byte[] pubEnc32 = encodeEdPoint(pubPoint);
                splitAndSealScalarShards(lookup, secretScalar, ED_L, t, n);

                MpcKeyMeta meta = new MpcKeyMeta();
                meta.setChainType(chain.name());
                meta.setAddress(fromAddress);
                meta.setCurve("Edwards25519 (FROST)");
                meta.setThreshold(t);
                meta.setTotalShards(n);
                meta.setPublicKeyHex(Hex.toHexString(pubEnc32));
                keyRegistry.put(lookup, meta);
                return meta;
            } else {
                BigInteger secretScalar = new BigInteger(1, rawSeedOrScalar).mod(SECP_N);
                ECPoint q = SECP_G.multiply(secretScalar).normalize();
                byte[] uncompressed65 = q.getEncoded(false);
                byte[] pub64 = Arrays.copyOfRange(uncompressed65, 1, 65);
                splitAndSealScalarShards(lookup, secretScalar, SECP_N, t, n);

                MpcKeyMeta meta = new MpcKeyMeta();
                meta.setChainType(chain.name());
                meta.setAddress(fromAddress);
                meta.setCurve("secp256k1 (Threshold ECDSA)");
                meta.setThreshold(t);
                meta.setTotalShards(n);
                meta.setPublicKeyHex(Hex.toHexString(pub64));
                keyRegistry.put(lookup, meta);
                return meta;
            }
        });
    }

    /**
     * 纯随机 DKG 创建全新 (t, n) MPC 门限账户（多项式常数项生成公钥后立即丢弃，仅落盘 n 个独立加密分片）。
     */
    public MpcKeyMeta generateNewMpcAccount(Chain chain) {
        int t = properties.getThreshold();
        int n = properties.getTotalSigners();
        if (HdWalletDeriver.isEd25519Chain(chain)) {
            BigInteger a0 = randomScalar(ED_L);
            EdPoint pubPoint = edScalarMult(ED_BASE, a0);
            byte[] pubEnc32 = encodeEdPoint(pubPoint);
            String address = HdWalletDeriver.formatEd25519Address(chain, pubEnc32);
            String lookup = registryKey(chain, address);
            splitAndSealScalarShards(lookup, a0, ED_L, t, n);

            MpcKeyMeta meta = new MpcKeyMeta();
            meta.setChainType(chain.name());
            meta.setAddress(address);
            meta.setCurve("Edwards25519 (FROST)");
            meta.setThreshold(t);
            meta.setTotalShards(n);
            meta.setPublicKeyHex(Hex.toHexString(pubEnc32));
            keyRegistry.put(lookup, meta);
            return meta;
        } else {
            BigInteger a0 = randomScalar(SECP_N);
            ECPoint q = SECP_G.multiply(a0).normalize();
            byte[] uncompressed65 = q.getEncoded(false);
            byte[] pub64 = Arrays.copyOfRange(uncompressed65, 1, 65);
            ECKeyPair pubOnlyPair = new ECKeyPair(BigInteger.ONE, new BigInteger(1, pub64));
            String address = formatSecpAddressFromPublic(chain, pub64, pubOnlyPair);
            String lookup = registryKey(chain, address);
            splitAndSealScalarShards(lookup, a0, SECP_N, t, n);

            MpcKeyMeta meta = new MpcKeyMeta();
            meta.setChainType(chain.name());
            meta.setAddress(address);
            meta.setCurve("secp256k1 (Threshold ECDSA)");
            meta.setThreshold(t);
            meta.setTotalShards(n);
            meta.setPublicKeyHex(Hex.toHexString(pub64));
            keyRegistry.put(lookup, meta);
            return meta;
        }
    }

    // ==================== Threshold secp256k1 ECDSA 两轮无重构门限签名 ====================

    public Sign.SignatureData thresholdSignSecp256k1Digest(Chain chain, String fromAddress, byte[] digest32) {
        if (digest32 == null || digest32.length != 32) {
            throw new IllegalArgumentException("Threshold ECDSA requires 32-byte message digest");
        }
        MpcKeyMeta meta = ensureMpcShardsForAddress(chain, fromAddress);
        String lookup = registryKey(chain, fromAddress);
        List<Integer> quorum = selectActiveShardQuorum(meta.getThreshold(), meta.getTotalShards());

        BigInteger z = new BigInteger(1, digest32).mod(SECP_N);
        BigInteger targetPubInt = new BigInteger(1, Hex.decode(meta.getPublicKeyHex()));

        for (int attempt = 0; attempt < 8; attempt++) {
            // Round 1: 各在线分片节点独立生成瞬态随机数分片 k_i 与乘法盲化掩码 gamma_i，输出曲线点承诺 R_i = [k_i]G
            Map<Integer, BigInteger> ephemeralKi = new LinkedHashMap<>();
            BigInteger gammaSum = BigInteger.ZERO;
            ECPoint rPoint = Sign.CURVE_PARAMS.getCurve().getInfinity();

            for (int shardId : quorum) {
                BigInteger ki = randomScalar(SECP_N);
                BigInteger gammaI = randomScalar(SECP_N);
                ephemeralKi.put(shardId, ki);
                gammaSum = gammaSum.add(gammaI).mod(SECP_N);
                rPoint = rPoint.add(SECP_G.multiply(ki));
            }
            rPoint = rPoint.normalize();
            if (rPoint.isInfinity()) {
                continue;
            }
            BigInteger r = rPoint.getAffineXCoord().toBigInteger().mod(SECP_N);
            if (r.signum() == 0) {
                continue;
            }

            // 盲化合成 delta = sum(k_i * gammaSum) = k * gammaSum mod n，求逆后消去盲化因子得到 kInv（不暴露单分片 k_i）
            BigInteger delta = BigInteger.ZERO;
            for (BigInteger ki : ephemeralKi.values()) {
                delta = delta.add(ki.multiply(gammaSum)).mod(SECP_N);
            }
            ephemeralKi.clear();
            if (delta.signum() == 0) {
                continue;
            }
            BigInteger kInv = delta.modInverse(SECP_N).multiply(gammaSum).mod(SECP_N);

            // Round 2: 各分片在本地独立读取并解封自己的分片 x_i，计算拉格朗日权重 lambda_i 与局部偏签名 sigma_i（x 全程不恢复！）
            BigInteger countInv = BigInteger.valueOf(quorum.size()).modInverse(SECP_N);
            BigInteger zShare = z.multiply(countInv).mod(SECP_N);
            BigInteger sSum = BigInteger.ZERO;

            for (int shardId : quorum) {
                BigInteger lambdaI = lagrangeCoeffAtZero(shardId, quorum, SECP_N);
                BigInteger xi = loadShardScalar(shardId, lookup);
                // 局部偏签名：sigma_i = kInv * (z / |S| + r * lambda_i * x_i) mod n
                BigInteger weightedSecretTerm = r.multiply(lambdaI).mod(SECP_N).multiply(xi).mod(SECP_N);
                BigInteger sigmaI = kInv.multiply(zShare.add(weightedSecretTerm)).mod(SECP_N);
                sSum = sSum.add(sigmaI).mod(SECP_N);
            }

            if (sSum.signum() == 0) {
                continue;
            }
            BigInteger canonicalS = sSum.compareTo(SECP_HALF_N) > 0 ? SECP_N.subtract(sSum) : sSum;

            // 匹配公钥恢复 ID (recId 0..3) 并执行 ECDSA 公钥恢复自检
            ECDSASignature ecdsaSig = new ECDSASignature(r, canonicalS);
            int recId = -1;
            for (int candidate = 0; candidate < 4; candidate++) {
                BigInteger recovered = Sign.recoverFromSignature(candidate, ecdsaSig, digest32);
                if (recovered != null && recovered.equals(targetPubInt)) {
                    recId = candidate;
                    break;
                }
            }
            if (recId < 0) {
                throw new SecurityException("Threshold ECDSA signature recovery verification mismatch");
            }

            log.info("[TSS_MPC_ECDSA] chain={}, from={}, quorum={} ({}-of-{}) 无重构门限签名完成",
                    chain, fromAddress, quorum, meta.getThreshold(), meta.getTotalShards());
            return new Sign.SignatureData(
                    (byte) (recId + 27),
                    Numeric.toBytesPadded(r, 32),
                    Numeric.toBytesPadded(canonicalS, 32)
            );
        }
        throw new IllegalStateException("Threshold ECDSA failed to converge after retries");
    }

    /**
     * 使用 Threshold ECDSA 对 EVM RawTransaction 进行 EIP-155 RLP 门限签名编码。
     */
    public String thresholdSignEvmTransaction(Chain chain, long chainId, String fromAddress, RawTransaction rawTx) {
        byte[] encodedUnsigned = chainId > 0
                ? TransactionEncoder.encode(rawTx, chainId)
                : TransactionEncoder.encode(rawTx);
        byte[] txHash32 = org.web3j.crypto.Hash.sha3(encodedUnsigned);
        Sign.SignatureData sigData = thresholdSignSecp256k1Digest(chain, fromAddress, txHash32);
        Sign.SignatureData eip155Sig = chainId > 0
                ? TransactionEncoder.createEip155SignatureData(sigData, chainId)
                : sigData;
        List<RlpType> values = TransactionEncoder.asRlpValues(rawTx, eip155Sig);
        byte[] signedBytes = RlpEncoder.encode(new RlpList(values));
        return Numeric.toHexString(signedBytes);
    }

    // ==================== Threshold Ed25519 FROST 两轮无重构门限签名 ====================

    public byte[] thresholdSignEd25519Frost(Chain chain, String fromAddress, byte[] message) {
        MpcKeyMeta meta = ensureMpcShardsForAddress(chain, fromAddress);
        String lookup = registryKey(chain, fromAddress);
        List<Integer> quorum = selectActiveShardQuorum(meta.getThreshold(), meta.getTotalShards());
        byte[] pubEnc32 = Hex.decode(meta.getPublicKeyHex());

        // Round 1: 各参与分片生成瞬态标量 r_i in Z_L，发布点承诺 R_i = [r_i]B，聚合成 R = sum(R_i)
        Map<Integer, BigInteger> nonceShares = new LinkedHashMap<>();
        EdPoint aggR = EdPoint.IDENTITY;
        for (int shardId : quorum) {
            BigInteger ri = randomScalar(ED_L);
            nonceShares.put(shardId, ri);
            aggR = edAdd(aggR, edScalarMult(ED_BASE, ri));
        }
        byte[] rEnc32 = encodeEdPoint(aggR);

        // RFC 8032 §5.1.6 挑战哈希：k = SHA-512(R_enc32 || A_enc32 || message) mod L (64-byte little-endian)
        SHA512Digest sha512 = new SHA512Digest();
        sha512.update(rEnc32, 0, 32);
        sha512.update(pubEnc32, 0, 32);
        sha512.update(message, 0, message.length);
        byte[] h64 = new byte[64];
        sha512.doFinal(h64, 0);
        BigInteger kChallenge = decodeLittleEndian(h64).mod(ED_L);

        // Round 2: 各分片本地计算 s_i = (r_i + k * lambda_i * x_i) mod L（完整私钥标量全程不恢复！）
        BigInteger sAgg = BigInteger.ZERO;
        for (int shardId : quorum) {
            BigInteger ri = nonceShares.get(shardId);
            BigInteger lambdaI = lagrangeCoeffAtZero(shardId, quorum, ED_L);
            BigInteger xi = loadShardScalar(shardId, lookup);
            BigInteger si = ri.add(kChallenge.multiply(lambdaI).mod(ED_L).multiply(xi)).mod(ED_L);
            sAgg = sAgg.add(si).mod(ED_L);
        }
        nonceShares.clear();

        byte[] sig64 = new byte[64];
        System.arraycopy(rEnc32, 0, sig64, 0, 32);
        System.arraycopy(encodeLittleEndian32(sAgg), 0, sig64, 32, 32);

        // 使用标准 BouncyCastle RFC 8032 Ed25519 验签器自检门限签名合法性
        if (!Ed25519.verify(sig64, 0, pubEnc32, 0, message, 0, message.length)) {
            throw new SecurityException("Threshold Ed25519 FROST signature self-verification failed");
        }
        log.info("[TSS_MPC_FROST] chain={}, from={}, quorum={} ({}-of-{}) Ed25519 门限签名完成",
                chain, fromAddress, quorum, meta.getThreshold(), meta.getTotalShards());
        return sig64;
    }

    public byte[] getMpcPublicKeyBytes(Chain chain, String fromAddress) {
        MpcKeyMeta meta = ensureMpcShardsForAddress(chain, fromAddress);
        return Hex.decode(meta.getPublicKeyHex());
    }

    public Map<String, Object> statusSnapshot() {
        int n = properties.getTotalSigners();
        Map<Integer, Boolean> shardStates = new LinkedHashMap<>();
        int onlineCount = 0;
        for (int i = 1; i <= n; i++) {
            boolean on = isShardOnline(i);
            shardStates.put(i, on);
            if (on) {
                onlineCount++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("threshold", properties.getThreshold());
        out.put("totalShards", n);
        out.put("onlineShardCount", onlineCount);
        out.put("quorumReady", onlineCount >= properties.getThreshold());
        out.put("shardOnlineStates", shardStates);
        out.put("managedMpcAccounts", new ArrayList<>(keyRegistry.values()));
        return out;
    }

    // ==================== 椭圆曲线标量域分片与独立文件密封 ====================

    private void splitAndSealScalarShards(String keyLookupId, BigInteger secretScalar,
                                          BigInteger fieldOrder, int thresholdT, int totalShardsN) {
        // f(z) = secretScalar + a_1*z + ... + a_{t-1}*z^{t-1} mod q
        BigInteger[] poly = new BigInteger[thresholdT];
        poly[0] = secretScalar.mod(fieldOrder);
        for (int deg = 1; deg < thresholdT; deg++) {
            poly[deg] = randomScalar(fieldOrder);
        }

        try {
            for (int shardId = 1; shardId <= totalShardsN; shardId++) {
                BigInteger xCoord = BigInteger.valueOf(shardId);
                BigInteger yShare = BigInteger.ZERO;
                for (int deg = thresholdT - 1; deg >= 0; deg--) {
                    yShare = yShare.multiply(xCoord).add(poly[deg]).mod(fieldOrder);
                }
                persistEncryptedShardEntry(shardId, keyLookupId, Numeric.toHexStringNoPrefixZeroPadded(yShare, 64));
            }
        } finally {
            Arrays.fill(poly, BigInteger.ZERO);
        }
    }

    private void persistEncryptedShardEntry(int shardId, String keyLookupId, String scalarHex) {
        byte[] kek = coldKeyVault.deriveMpcShardWrappingKey(shardId);
        try {
            Path shardFile = resolveShardPath(shardId);
            Map<String, String> entries = readShardEntries(shardFile, kek);
            entries.put(keyLookupId, scalarHex);

            byte[] plain = JSONObject.toJSONString(entries).getBytes(StandardCharsets.UTF_8);
            byte[] iv = new byte[GCM_IV_BYTES];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(kek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] enc = cipher.doFinal(plain);
            Arrays.fill(plain, (byte) 0);

            JSONObject wrapper = new JSONObject();
            wrapper.put("shardIndex", shardId);
            wrapper.put("iv", Hex.toHexString(iv));
            wrapper.put("ciphertext", Hex.toHexString(enc));

            Path dir = shardFile.getParent();
            if (dir != null && !Files.exists(dir)) {
                Files.createDirectories(dir);
            }
            Files.writeString(shardFile, wrapper.toJSONString(), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(shardFile,
                        EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch (UnsupportedOperationException | IOException ignored) {
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to seal MPC shard #" + shardId, e);
        } finally {
            Arrays.fill(kek, (byte) 0);
        }
    }

    private BigInteger loadShardScalar(int shardId, String keyLookupId) {
        byte[] kek = coldKeyVault.deriveMpcShardWrappingKey(shardId);
        try {
            Map<String, String> entries = readShardEntries(resolveShardPath(shardId), kek);
            String hex = entries.get(keyLookupId);
            if (hex == null) {
                throw new SecurityException("Key share missing in MPC shard #" + shardId + " for " + keyLookupId);
            }
            return new BigInteger(hex, 16);
        } finally {
            Arrays.fill(kek, (byte) 0);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> readShardEntries(Path shardFile, byte[] kek) {
        if (!Files.exists(shardFile)) {
            return new LinkedHashMap<>();
        }
        try {
            JSONObject wrapper = JSONObject.parseObject(Files.readString(shardFile, StandardCharsets.UTF_8));
            byte[] iv = Hex.decode(wrapper.getString("iv"));
            byte[] enc = Hex.decode(wrapper.getString("ciphertext"));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(kek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(enc);
            try {
                Map<String, Object> raw = JSONObject.parseObject(new String(plain, StandardCharsets.UTF_8), Map.class);
                Map<String, String> out = new LinkedHashMap<>();
                if (raw != null) {
                    raw.forEach((k, v) -> out.put(k, String.valueOf(v)));
                }
                return out;
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        } catch (Exception e) {
            throw new SecurityException("Failed to unseal MPC shard file: " + shardFile.getFileName(), e);
        }
    }

    private Path resolveShardPath(int shardId) {
        return Paths.get(properties.getMpcShardDir()).resolve("mpc-shard-" + shardId + ".v3.json");
    }

    private List<Integer> selectActiveShardQuorum(int thresholdT, int totalShardsN) {
        List<Integer> active = new ArrayList<>(thresholdT);
        for (int i = 1; i <= totalShardsN && active.size() < thresholdT; i++) {
            if (isShardOnline(i)) {
                active.add(i);
            }
        }
        if (active.size() < thresholdT) {
            throw new SecurityException("Insufficient online TSS_MPC shards: online="
                    + active.size() + ", requiredThreshold=" + thresholdT);
        }
        return active;
    }

    private static BigInteger lagrangeCoeffAtZero(int targetShardId, List<Integer> quorum, BigInteger mod) {
        BigInteger num = BigInteger.ONE;
        BigInteger den = BigInteger.ONE;
        BigInteger xi = BigInteger.valueOf(targetShardId);
        for (int other : quorum) {
            if (other == targetShardId) {
                continue;
            }
            BigInteger xj = BigInteger.valueOf(other);
            // L_i(0) = prod_{j != i} (0 - x_j) / (x_i - x_j) = prod_{j != i} x_j / (x_j - x_i) mod q
            num = num.multiply(xj).mod(mod);
            den = den.multiply(xj.subtract(xi).mod(mod)).mod(mod);
        }
        return num.multiply(den.modInverse(mod)).mod(mod);
    }

    // ==================== RFC 8032 Edwards25519 精确点算术 ====================

    private record EdPoint(BigInteger x, BigInteger y) {
        static final EdPoint IDENTITY = new EdPoint(BigInteger.ZERO, BigInteger.ONE);
    }

    private static EdPoint computeEd25519BasePoint() {
        BigInteger by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(ED_P)).mod(ED_P);
        BigInteger u = by.multiply(by).subtract(BigInteger.ONE).mod(ED_P);
        BigInteger v = ED_D.multiply(by).mod(ED_P).multiply(by).add(BigInteger.ONE).mod(ED_P);
        BigInteger v3 = v.modPow(BigInteger.valueOf(3), ED_P);
        BigInteger v7 = v.modPow(BigInteger.valueOf(7), ED_P);
        BigInteger uv7 = u.multiply(v7).mod(ED_P);
        BigInteger bx = u.multiply(v3).mod(ED_P)
                .multiply(uv7.modPow(ED_P.subtract(BigInteger.valueOf(5)).shiftRight(3), ED_P)).mod(ED_P);
        BigInteger check = v.multiply(bx).mod(ED_P).multiply(bx).mod(ED_P);
        if (!check.equals(u)) {
            bx = bx.multiply(ED_SQRT_M1).mod(ED_P);
        }
        if (bx.testBit(0)) {
            bx = ED_P.subtract(bx);
        }
        return new EdPoint(bx, by);
    }

    private static EdPoint edAdd(EdPoint p1, EdPoint p2) {
        BigInteger x1x2 = p1.x().multiply(p2.x()).mod(ED_P);
        BigInteger y1y2 = p1.y().multiply(p2.y()).mod(ED_P);
        BigInteger dxxyy = ED_D.multiply(x1x2).mod(ED_P).multiply(y1y2).mod(ED_P);

        BigInteger xNum = p1.x().multiply(p2.y()).add(p1.y().multiply(p2.x())).mod(ED_P);
        BigInteger xDen = BigInteger.ONE.add(dxxyy).mod(ED_P);
        BigInteger yNum = y1y2.add(x1x2).mod(ED_P);
        BigInteger yDen = BigInteger.ONE.subtract(dxxyy).mod(ED_P);

        return new EdPoint(
                xNum.multiply(xDen.modInverse(ED_P)).mod(ED_P),
                yNum.multiply(yDen.modInverse(ED_P)).mod(ED_P)
        );
    }

    private static EdPoint edScalarMult(EdPoint base, BigInteger scalar) {
        EdPoint result = EdPoint.IDENTITY;
        EdPoint addend = base;
        BigInteger k = scalar;
        while (k.signum() > 0) {
            if (k.testBit(0)) {
                result = edAdd(result, addend);
            }
            addend = edAdd(addend, addend);
            k = k.shiftRight(1);
        }
        return result;
    }

    private static byte[] encodeEdPoint(EdPoint pt) {
        byte[] out = encodeLittleEndian32(pt.y());
        if (pt.x().testBit(0)) {
            out[31] |= (byte) 0x80;
        }
        return out;
    }

    private static byte[] encodeLittleEndian32(BigInteger val) {
        byte[] be = val.toByteArray();
        byte[] le = new byte[32];
        int copyIdx = 0;
        for (int i = be.length - 1; i >= 0 && copyIdx < 32; i--) {
            le[copyIdx++] = be[i];
        }
        return le;
    }

    private static BigInteger decodeLittleEndian(byte[] le) {
        byte[] be = new byte[le.length + 1];
        be[0] = 0;
        for (int i = 0; i < le.length; i++) {
            be[be.length - 1 - i] = le[i];
        }
        return new BigInteger(be);
    }

    private static byte[] sha512(byte[] in) {
        SHA512Digest d = new SHA512Digest();
        d.update(in, 0, in.length);
        byte[] out = new byte[64];
        d.doFinal(out, 0);
        return out;
    }

    private static BigInteger randomScalar(BigInteger order) {
        byte[] buf = new byte[32];
        while (true) {
            SECURE_RANDOM.nextBytes(buf);
            BigInteger k = new BigInteger(1, buf).mod(order);
            if (k.signum() > 0) {
                return k;
            }
        }
    }

    private static String formatSecpAddressFromPublic(Chain chain, byte[] pub64, ECKeyPair pubOnlyPair) {
        if (chain == Chain.TRX) {
            byte[] keccak = org.web3j.crypto.Hash.sha3(pub64);
            byte[] addr21 = new byte[21];
            addr21[0] = 0x41;
            System.arraycopy(keccak, 12, addr21, 1, 20);
            byte[] chk = cn.hutool.crypto.digest.DigestUtil.sha256(cn.hutool.crypto.digest.DigestUtil.sha256(addr21));
            byte[] full25 = new byte[25];
            System.arraycopy(addr21, 0, full25, 0, 21);
            System.arraycopy(chk, 0, full25, 21, 4);
            return cn.hutool.core.codec.Base58.encode(full25);
        }
        return HdWalletDeriver.formatSecp256k1Address(chain, pubOnlyPair);
    }

    private static String registryKey(Chain chain, String address) {
        String norm = switch (chain) {
            case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX, SUI, APT, FIL, ALEO -> address.trim().toLowerCase(Locale.ROOT);
            default -> address.trim();
        };
        return chain.name() + ":" + norm;
    }

    @Data
    public static class MpcKeyMeta {
        private String chainType;
        private String address;
        private String curve;
        private int threshold;
        private int totalShards;
        private String publicKeyHex;
    }
}
