package com.dhlyf.walletcold.security;

import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletmodel.common.Chain;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 机构级冷钱包加密密钥库（Encrypted Keystore V3 + BIP-32/SLIP-0010 HD Vault）：
 * 1. 零明文落盘：主种子（512-bit Master Seed）与外部导入热钱包私钥全部封装在本地 0600 权限的 Keystore V3 文件中；
 * 2. 抗暴力破解 KDF：采用 PBKDF2-HMAC-SHA512（210,000 次迭代 + 256-bit 随机盐）从操作员口令派生 KEK，口令与 KEK 永不落盘且用完即擦除；
 * 3. 认证信封加密：采用 AES-256-GCM（96-bit 随机 IV + 128-bit Tag + AAD 绑定）保护密钥库载荷；
 * 4. 瞬态内存签名：子私钥仅在签名瞬间按需在内存中派生，并在 finally 块中强制 Arrays.fill(0) 销毁。
 */
@Component
@Slf4j
public class ColdKeyVault {

    private static final int KEYSTORE_VERSION = 3;
    private static final int PBKDF2_ITERATIONS = 210_000;
    private static final int SALT_BYTES = 32;
    private static final int KEK_BITS = 256;
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int MASTER_SEED_BYTES = 64;
    private static final byte[] KEYSTORE_AAD = "wallet-central-keystore-v3".getBytes(StandardCharsets.UTF_8);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 可选环境变量口令（生产环境默认留空，启动后处于 SEALED 锁定态，需由管理员通过 /cold/vault/init 或 /cold/vault/unlock 解锁）。
     */
    @Value("${cold.vault.passphrase:}")
    private String bootstrapPassphrase;

    @Value("${cold.keystore.path:${user.home}/.wallet-central/cold-vault/keystore.v3.json}")
    private String keystorePathConfig;

    private final Object vaultMonitor = new Object();

    /** 仅在解锁态驻留于易失内存，lock() 或进程退出时强制清零 */
    private byte[] activeMasterSeed;
    private char[] activePassphraseForReseal;
    private final Map<String, Integer> nextDepositIndexByChain = new ConcurrentHashMap<>();
    private final Map<String, String> addressToHdPath = new ConcurrentHashMap<>();
    private final Map<String, String> hotAddressByChain = new ConcurrentHashMap<>();
    /** 仅针对迁移导入的外部独立私钥（在内存中以 DEK 二次加密保存，不以明文常驻） */
    private byte[] transientMemoryDek;
    private final Map<String, byte[]> importedSealedKeys = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        Path path = resolveKeystorePath();
        if (StringUtils.hasText(bootstrapPassphrase)) {
            char[] pass = bootstrapPassphrase.trim().toCharArray();
            bootstrapPassphrase = null;
            try {
                if (Files.exists(path)) {
                    unlock(pass);
                } else {
                    initializeNewVault(pass, null);
                }
            } finally {
                Arrays.fill(pass, '\0');
            }
        } else {
            log.info("[COLD_KEYSTORE_V3] 冷钱包启动处于 SEALED 密封锁定态 (keystoreExists={})，等待管理员口令解锁",
                    Files.exists(path));
        }
    }

    @PreDestroy
    public void lock() {
        synchronized (vaultMonitor) {
            if (activeMasterSeed != null) {
                Arrays.fill(activeMasterSeed, (byte) 0);
                activeMasterSeed = null;
            }
            if (activePassphraseForReseal != null) {
                Arrays.fill(activePassphraseForReseal, '\0');
                activePassphraseForReseal = null;
            }
            if (transientMemoryDek != null) {
                Arrays.fill(transientMemoryDek, (byte) 0);
                transientMemoryDek = null;
            }
            for (byte[] buf : importedSealedKeys.values()) {
                Arrays.fill(buf, (byte) 0);
            }
            importedSealedKeys.clear();
            addressToHdPath.clear();
            hotAddressByChain.clear();
            nextDepositIndexByChain.clear();
            log.info("[COLD_KEYSTORE_V3] 冷钱包内存主种子与会话密钥已彻底清零并进入 SEALED 锁定态");
        }
    }

    public boolean isInitialized() {
        return Files.exists(resolveKeystorePath());
    }

    public boolean isUnlocked() {
        synchronized (vaultMonitor) {
            return activeMasterSeed != null;
        }
    }

    public Map<String, String> getHotAddressesSnapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(hotAddressByChain));
    }

    public String getHotWalletAddress(Chain chain) {
        return hotAddressByChain.get(chain.name());
    }

    /**
     * 初始化全新 Keystore V3（生成 512-bit CSPRNG 主种子或基于 BIP-39 助记词派生主种子），并以 PBKDF2 + AES-256-GCM 密封落盘。
     */
    public Map<String, String> initializeNewVault(char[] passphrase, String optionalMnemonic) {
        validatePassphrase(passphrase);
        synchronized (vaultMonitor) {
            Path path = resolveKeystorePath();
            if (Files.exists(path)) {
                throw new IllegalStateException("Keystore V3 已存在，请调用 unlock 解锁，禁止覆盖已有密钥库: " + path);
            }
            lock();

            byte[] seed = new byte[MASTER_SEED_BYTES];
            if (StringUtils.hasText(optionalMnemonic)) {
                byte[] derived = deriveBip39Seed(optionalMnemonic.trim().toCharArray(), passphrase);
                System.arraycopy(derived, 0, seed, 0, MASTER_SEED_BYTES);
                Arrays.fill(derived, (byte) 0);
            } else {
                SECURE_RANDOM.nextBytes(seed);
            }

            this.activeMasterSeed = seed;
            this.activePassphraseForReseal = Arrays.copyOf(passphrase, passphrase.length);
            this.transientMemoryDek = randomBytes(32);

            registerDefaultHotWalletsLocked();
            persistKeystoreV3Locked();
            log.info("[COLD_KEYSTORE_V3] 全新 HD Keystore V3 初始化并密封落盘完成 path={}, chains={}",
                    path, hotAddressByChain.size());
            return getHotAddressesSnapshot();
        }
    }

    /**
     * 解锁现有 Keystore V3（若尚未初始化则自动初始化，方便首次受控引导）。
     */
    public Map<String, String> unlockOrInitialize(String passphraseStr) {
        if (!StringUtils.hasText(passphraseStr)) {
            throw new IllegalArgumentException("Vault passphrase must not be empty");
        }
        char[] pass = passphraseStr.trim().toCharArray();
        try {
            if (!isInitialized()) {
                return initializeNewVault(pass, null);
            }
            return unlock(pass);
        } finally {
            Arrays.fill(pass, '\0');
        }
    }

    public Map<String, String> unlock(char[] passphrase) {
        validatePassphrase(passphrase);
        synchronized (vaultMonitor) {
            Path path = resolveKeystorePath();
            if (!Files.exists(path)) {
                throw new IllegalStateException("Keystore V3 尚未初始化，请先调用 /cold/vault/init");
            }
            try {
                String rawJson = Files.readString(path, StandardCharsets.UTF_8);
                KeystoreV3File ks = JSONObject.parseObject(rawJson, KeystoreV3File.class);
                if (ks == null || ks.getVersion() != KEYSTORE_VERSION || ks.getCrypto() == null) {
                    throw new SecurityException("Unsupported or corrupted Keystore V3 format");
                }

                byte[] salt = Hex.decode(ks.getCrypto().getKdfparams().getSalt());
                int iterations = ks.getCrypto().getKdfparams().getIterations();
                byte[] iv = Hex.decode(ks.getCrypto().getCipherparams().getIv());
                byte[] cipherAndTag = Hex.decode(ks.getCrypto().getCiphertext());

                byte[] kek = derivePbkdf2Key(passphrase, salt, iterations, KEK_BITS);
                byte[] plainBytes;
                try {
                    plainBytes = aesGcmDecrypt(kek, iv, cipherAndTag, KEYSTORE_AAD);
                } finally {
                    Arrays.fill(kek, (byte) 0);
                }

                VaultStatePayload state;
                try {
                    state = JSONObject.parseObject(new String(plainBytes, StandardCharsets.UTF_8), VaultStatePayload.class);
                } finally {
                    Arrays.fill(plainBytes, (byte) 0);
                }

                lock();
                this.activeMasterSeed = Base64.getDecoder().decode(state.getMasterSeedBase64());
                this.activePassphraseForReseal = Arrays.copyOf(passphrase, passphrase.length);
                this.transientMemoryDek = randomBytes(32);

                if (state.getNextDepositIndexByChain() != null) {
                    this.nextDepositIndexByChain.putAll(state.getNextDepositIndexByChain());
                }
                if (state.getAddressToHdPath() != null) {
                    this.addressToHdPath.putAll(state.getAddressToHdPath());
                }
                if (state.getImportedKeysHex() != null) {
                    for (Map.Entry<String, String> entry : state.getImportedKeysHex().entrySet()) {
                        byte[] rawKey = Hex.decode(entry.getValue());
                        try {
                            this.importedSealedKeys.put(entry.getKey(), sealInMemory(rawKey));
                        } finally {
                            Arrays.fill(rawKey, (byte) 0);
                        }
                    }
                }
                // 清理反序列化临时明文引用
                state.setMasterSeedBase64(null);
                if (state.getImportedKeysHex() != null) {
                    state.getImportedKeysHex().clear();
                }

                registerDefaultHotWalletsLocked();
                log.info("[COLD_KEYSTORE_V3] Keystore V3 验证通过并已在内存解锁 (PBKDF2 iter={}, managedAddresses={})",
                        iterations, addressToHdPath.size() + importedSealedKeys.size());
                return getHotAddressesSnapshot();
            } catch (IOException e) {
                throw new IllegalStateException("Failed to read Keystore V3 file", e);
            }
        }
    }

    /**
     * 为指定公链派生下一个 BIP-44 / SLIP-0010 确定性充值地址，仅返回公开地址、HD 路径与公钥指纹，私钥永不外泄。
     */
    public HdWalletDeriver.DerivedAddressMeta deriveNextDepositAddress(Chain chain) {
        synchronized (vaultMonitor) {
            requireUnlockedLocked();
            int nextIndex = nextDepositIndexByChain.getOrDefault(chain.name(), 0);
            String hdPath = HdWalletDeriver.buildHdPath(chain, 0, nextIndex);
            HdWalletDeriver.DerivedAddressMeta meta = HdWalletDeriver.derivePublicMeta(activeMasterSeed, chain, hdPath);

            nextDepositIndexByChain.put(chain.name(), nextIndex + 1);
            addressToHdPath.put(addressKey(chain, meta.address()), hdPath);
            persistKeystoreV3Locked();
            return meta;
        }
    }

    /**
     * 安全导入外部已有私钥（仅限冷钱包管理员接口调用，立即密封进 Keystore V3 并擦除入参字节）。
     */
    public HdWalletDeriver.DerivedAddressMeta importExternalKey(Chain chain, String plainHexKey, boolean setAsHotWallet) {
        if (!StringUtils.hasText(plainHexKey)) {
            throw new IllegalArgumentException("Key hex must not be empty");
        }
        String cleanHex = plainHexKey.trim().startsWith("0x") || plainHexKey.trim().startsWith("0X")
                ? plainHexKey.trim().substring(2)
                : plainHexKey.trim();
        byte[] keyBytes = Hex.decode(cleanHex);
        try {
            synchronized (vaultMonitor) {
                requireUnlockedLocked();
                HdWalletDeriver.DerivedAddressMeta meta =
                        HdWalletDeriver.derivePublicMetaFromPrivateKey(chain, "IMPORTED_KEYSTORE_V3", keyBytes);
                importedSealedKeys.put(addressKey(chain, meta.address()), sealInMemory(keyBytes));
                if (setAsHotWallet) {
                    hotAddressByChain.put(chain.name(), meta.address());
                }
                persistKeystoreV3Locked();
                log.info("[COLD_KEYSTORE_V3] 外部密钥已密封导入 Keystore V3 chain={}, address={}, fingerprint={}",
                        chain, meta.address(), meta.keyFingerprint());
                return meta;
            }
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 瞬态内存签名：根据 (chain, fromAddress) 在冷钱包内部即时派生/解封 32 字节私钥，执行签名回调后立即在 finally 中清零！
     */
    public <R> R withSigningKey(Chain chain, String fromAddress, Function<byte[], R> signerCallback) {
        if (!StringUtils.hasText(fromAddress)) {
            throw new SecurityException("Missing signing fromAddress — raw private keys are strictly forbidden");
        }
        byte[] keyBytes;
        synchronized (vaultMonitor) {
            requireUnlockedLocked();
            String lookupKey = addressKey(chain, fromAddress);
            byte[] sealedImported = importedSealedKeys.get(lookupKey);
            if (sealedImported != null) {
                keyBytes = unsealFromMemory(sealedImported);
            } else {
                String hdPath = addressToHdPath.get(lookupKey);
                if (hdPath == null) {
                    // 兼容同一 EVM 地址跨 EVM 兼容链复用的场景（例如使用 ETH 热钱包地址在 EVM 链签名）
                    hdPath = findCrossEvmHdPathLocked(chain, fromAddress);
                }
                if (hdPath == null) {
                    throw new SecurityException("Managed key not found in Cold Keystore V3 for " + chain + " address: " + fromAddress);
                }
                Chain derivationChain = resolveChainFromHdPath(chain, hdPath);
                keyBytes = HdWalletDeriver.derivePrivateKeyBytes(activeMasterSeed, derivationChain, hdPath);
            }
        }
        try {
            return signerCallback.apply(keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 为链上原生多签（ONCHAIN_MULTISIG）在冷钱包内存中瞬态派生 N 个独立共签人（Cosigner）子私钥，执行回调后在 finally 中全部清零。
     * 派生路径：account = 2（多签专用隔离账户空间），m/44'/{coinType}'/2'/0/{cosignerIdx} 或 m/44'/{coinType}'/2'/{cosignerIdx}'
     */
    public <R> R withCosignerKeys(Chain chain, int totalCosignersN,
                                  Function<java.util.List<byte[]>, R> callback) {
        if (totalCosignersN < 1 || totalCosignersN > 16) {
            throw new IllegalArgumentException("Invalid cosigner count: " + totalCosignersN);
        }
        java.util.List<byte[]> keys = new java.util.ArrayList<>(totalCosignersN);
        try {
            synchronized (vaultMonitor) {
                requireUnlockedLocked();
                for (int i = 0; i < totalCosignersN; i++) {
                    String path = HdWalletDeriver.buildHdPath(chain, 2, i);
                    keys.add(HdWalletDeriver.derivePrivateKeyBytes(activeMasterSeed, chain, path));
                }
            }
            return callback.apply(keys);
        } finally {
            for (byte[] k : keys) {
                Arrays.fill(k, (byte) 0);
            }
        }
    }

    /**
     * 获取当前解锁态口令派生出的独立 MPC 分片加密密钥（32 字节），用于加密各独立 TSS_MPC 分片文件，不暴露主种子。
     */
    public byte[] deriveMpcShardWrappingKey(int shardIndex) {
        synchronized (vaultMonitor) {
            requireUnlockedLocked();
            byte[] salt = ("wallet-central-mpc-shard-kek-" + shardIndex).getBytes(StandardCharsets.UTF_8);
            return derivePbkdf2Key(activePassphraseForReseal, salt, 20_000, KEK_BITS);
        }
    }

    private String findCrossEvmHdPathLocked(Chain targetChain, String fromAddress) {
        if (!isEvmChain(targetChain)) {
            return null;
        }
        String norm = normalizeAddress(Chain.ETH, fromAddress);
        for (Chain evm : new Chain[]{Chain.ETH, Chain.BNB, Chain.POLYGON, Chain.ARB, Chain.OP, Chain.BASE, Chain.AVAX}) {
            String candidate = addressToHdPath.get(evm.name() + ":" + norm);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private Chain resolveChainFromHdPath(Chain fallback, String hdPath) {
        for (Chain c : Chain.values()) {
            String prefix = "m/44'/" + HdWalletDeriver.slip44CoinType(c) + "'/";
            if (hdPath.startsWith(prefix)) {
                return c;
            }
        }
        return fallback;
    }

    private static boolean isEvmChain(Chain chain) {
        return switch (chain) {
            case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX -> true;
            default -> false;
        };
    }

    private void registerDefaultHotWalletsLocked() {
        for (Chain chain : Chain.values()) {
            String hotPath = HdWalletDeriver.buildHdPath(chain, 1, 0);
            HdWalletDeriver.DerivedAddressMeta meta = HdWalletDeriver.derivePublicMeta(activeMasterSeed, chain, hotPath);
            addressToHdPath.put(addressKey(chain, meta.address()), hotPath);
            hotAddressByChain.putIfAbsent(chain.name(), meta.address());
        }
    }

    private void persistKeystoreV3Locked() {
        requireUnlockedLocked();
        VaultStatePayload payload = new VaultStatePayload();
        payload.setMasterSeedBase64(Base64.getEncoder().encodeToString(activeMasterSeed));
        payload.setNextDepositIndexByChain(new LinkedHashMap<>(nextDepositIndexByChain));
        payload.setAddressToHdPath(new LinkedHashMap<>(addressToHdPath));

        Map<String, String> importedPlainMap = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : importedSealedKeys.entrySet()) {
            byte[] raw = unsealFromMemory(entry.getValue());
            try {
                importedPlainMap.put(entry.getKey(), Hex.toHexString(raw));
            } finally {
                Arrays.fill(raw, (byte) 0);
            }
        }
        payload.setImportedKeysHex(importedPlainMap);

        byte[] plainBytes = JSONObject.toJSONString(payload).getBytes(StandardCharsets.UTF_8);
        payload.setMasterSeedBase64(null);
        importedPlainMap.clear();

        byte[] salt = randomBytes(SALT_BYTES);
        byte[] iv = randomBytes(GCM_IV_BYTES);
        byte[] kek = derivePbkdf2Key(activePassphraseForReseal, salt, PBKDF2_ITERATIONS, KEK_BITS);
        byte[] cipherAndTag;
        try {
            cipherAndTag = aesGcmEncrypt(kek, iv, plainBytes, KEYSTORE_AAD);
        } finally {
            Arrays.fill(kek, (byte) 0);
            Arrays.fill(plainBytes, (byte) 0);
        }

        KeystoreV3File ks = new KeystoreV3File();
        ks.setVersion(KEYSTORE_VERSION);
        ks.setId(UUID.randomUUID().toString());
        CryptoSection crypto = new CryptoSection();
        crypto.setCipher("aes-256-gcm");
        CipherParams cp = new CipherParams();
        cp.setIv(Hex.toHexString(iv));
        crypto.setCipherparams(cp);
        crypto.setCiphertext(Hex.toHexString(cipherAndTag));
        crypto.setKdf("pbkdf2-hmac-sha512");
        KdfParams kp = new KdfParams();
        kp.setDklen(32);
        kp.setIterations(PBKDF2_ITERATIONS);
        kp.setPrf("hmac-sha512");
        kp.setSalt(Hex.toHexString(salt));
        crypto.setKdfparams(kp);
        ks.setCrypto(crypto);

        writeAtomic0600(resolveKeystorePath(), JSONObject.toJSONString(ks));
    }

    private byte[] sealInMemory(byte[] plainKey) {
        byte[] iv = randomBytes(GCM_IV_BYTES);
        byte[] enc = aesGcmEncrypt(transientMemoryDek, iv, plainKey, KEYSTORE_AAD);
        byte[] combined = new byte[iv.length + enc.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(enc, 0, combined, iv.length, enc.length);
        return combined;
    }

    private byte[] unsealFromMemory(byte[] sealed) {
        byte[] iv = Arrays.copyOfRange(sealed, 0, GCM_IV_BYTES);
        byte[] enc = Arrays.copyOfRange(sealed, GCM_IV_BYTES, sealed.length);
        return aesGcmDecrypt(transientMemoryDek, iv, enc, KEYSTORE_AAD);
    }

    private void requireUnlockedLocked() {
        if (activeMasterSeed == null || activePassphraseForReseal == null) {
            throw new IllegalStateException("ColdKeyVault 处于 SEALED 密封锁定态，请先通过管理员令牌调用 /cold/vault/unlock 解锁");
        }
    }

    private Path resolveKeystorePath() {
        return Paths.get(keystorePathConfig).toAbsolutePath().normalize();
    }

    private static String addressKey(Chain chain, String address) {
        return chain.name() + ":" + normalizeAddress(chain, address);
    }

    private static String normalizeAddress(Chain chain, String address) {
        String trimmed = address.trim();
        return switch (chain) {
            case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX, SUI, APT, FIL, ALEO -> trimmed.toLowerCase(Locale.ROOT);
            default -> trimmed;
        };
    }

    private static void validatePassphrase(char[] passphrase) {
        if (passphrase == null || passphrase.length < 12) {
            throw new IllegalArgumentException("Keystore V3 master passphrase must be at least 12 characters");
        }
    }

    private static byte[] derivePbkdf2Key(char[] passphrase, byte[] salt, int iterations, int keyBits) {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, iterations, keyBits);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512");
            return skf.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2-HMAC-SHA512 key derivation failed", e);
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] deriveBip39Seed(char[] mnemonic, char[] passphrase) {
        byte[] salt = ("mnemonic" + new String(passphrase)).getBytes(StandardCharsets.UTF_8);
        try {
            return derivePbkdf2Key(mnemonic, salt, 2048, 512);
        } finally {
            Arrays.fill(salt, (byte) 0);
        }
    }

    private static byte[] aesGcmEncrypt(byte[] key32, byte[] iv12, byte[] plain, byte[] aad) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv12));
            cipher.updateAAD(aad);
            return cipher.doFinal(plain);
        } catch (Exception e) {
            throw new IllegalStateException("AES-256-GCM encryption failed", e);
        }
    }

    private static byte[] aesGcmDecrypt(byte[] key32, byte[] iv12, byte[] cipherAndTag, byte[] aad) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv12));
            cipher.updateAAD(aad);
            return cipher.doFinal(cipherAndTag);
        } catch (Exception e) {
            throw new SecurityException("Keystore V3 passphrase invalid or ciphertext tampered (AES-256-GCM tag mismatch)", e);
        }
    }

    private static void writeAtomic0600(Path target, String json) {
        try {
            Path dir = target.getParent();
            if (dir != null && !Files.exists(dir)) {
                Files.createDirectories(dir);
                trySetPermissions(dir, EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE));
            }
            Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            trySetPermissions(tmp, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            trySetPermissions(target, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to persist Keystore V3 file: " + target, e);
        }
    }

    private static void trySetPermissions(Path path, Set<PosixFilePermission> perms) {
        try {
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem fallback
        }
    }

    private static byte[] randomBytes(int len) {
        byte[] out = new byte[len];
        SECURE_RANDOM.nextBytes(out);
        return out;
    }

    @Data
    public static class KeystoreV3File {
        private int version;
        private String id;
        private CryptoSection crypto;
    }

    @Data
    public static class CryptoSection {
        private String cipher;
        private CipherParams cipherparams;
        private String ciphertext;
        private String kdf;
        private KdfParams kdfparams;
    }

    @Data
    public static class CipherParams {
        private String iv;
    }

    @Data
    public static class KdfParams {
        private int dklen;
        private int iterations;
        private String prf;
        private String salt;
    }

    @Data
    public static class VaultStatePayload {
        private String masterSeedBase64;
        private Map<String, Integer> nextDepositIndexByChain;
        private Map<String, String> addressToHdPath;
        private Map<String, String> importedKeysHex;
    }
}
