package com.dhlyf.walletcold;

import cn.hutool.core.codec.Base58;
import cn.hutool.core.codec.Base64;
import cn.hutool.crypto.SecureUtil;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletcold.controller.ColdSignController;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletcold.security.HdWalletDeriver;
import com.dhlyf.walletmodel.base.SpringContextUtil;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.web.req.cool.CoolWalletFormatParam;
import com.dhlyf.walletmodel.web.req.cool.EvmRaw;
import com.dhlyf.walletmodel.web.req.cool.MultiChainSignRaws;
import com.dhlyf.walletmodel.web.req.cool.SolRaw;
import org.bouncycastle.util.encoders.Hex;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.web3j.crypto.SignedRawTransaction;
import org.web3j.crypto.TransactionDecoder;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 18 链 BIP-32/BIP-44/SLIP-0010 HD 密钥派生、Encrypted Keystore V3 (PBKDF2-HMAC-SHA512 + AES-256-GCM) 与零私钥跨网离线签名全链路单元测试
 */
class MultiChainColdWalletTest {

    private static final String TEST_PASSPHRASE = "UnitTest-Strong-Passphrase-2026!#";
    private static final String TEST_MNEMONIC = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";
    private static Path tempDir;
    private static Path keystoreFile;
    private static ColdKeyVault vault;
    private static ColdSignController signController;

    @BeforeAll
    static void setUp() throws Exception {
        tempDir = Files.createTempDirectory("wallet-cold-keystore-v3-test");
        keystoreFile = tempDir.resolve("keystore.v3.json");

        KeyPair reqRsa = SecureUtil.generateKeyPair("RSA", 2048);
        KeyPair coolRsa = SecureUtil.generateKeyPair("RSA", 2048);
        String reqPriv = Base64.encode(reqRsa.getPrivate().getEncoded());
        String reqPub = Base64.encode(reqRsa.getPublic().getEncoded());
        String coolPriv = Base64.encode(coolRsa.getPrivate().getEncoded());
        String coolPub = Base64.encode(coolRsa.getPublic().getEncoded());
        String signKey = "unit-test-sign-key-2026";

        MockEnvironment env = new MockEnvironment()
                .withProperty("REQUEST_PRIVATE_KEY", reqPriv)
                .withProperty("COOL_PUBLIC_KEY", coolPub)
                .withProperty("REQUEST_MD5_SIGN_KEY", signKey);

        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.setEnvironment(env);
        ctx.refresh();
        new SpringContextUtil().setApplicationContext(ctx);

        vault = new ColdKeyVault();
        ReflectionTestUtils.setField(vault, "keystorePathConfig", keystoreFile.toString());
        vault.initializeNewVault(TEST_PASSPHRASE.toCharArray(), TEST_MNEMONIC);

        com.dhlyf.walletcold.multisig.MultisigProperties msProps = new com.dhlyf.walletcold.multisig.MultisigProperties();
        msProps.setMpcShardDir(tempDir.resolve("mpc-shards").toString());
        signController = new ColdSignController(
                vault,
                msProps,
                new com.dhlyf.walletcold.multisig.PolicyQuorumEngine(msProps),
                new com.dhlyf.walletcold.multisig.OnChainMultisigEngine(vault, msProps),
                new com.dhlyf.walletcold.multisig.TssMpcEngine(vault, msProps)
        );
        ReflectionTestUtils.setField(signController, "coolPrivateKey", coolPriv);
        ReflectionTestUtils.setField(signController, "requestPublicKey", reqPub);
        ReflectionTestUtils.setField(signController, "requestSignKey", signKey);
        ReflectionTestUtils.setField(signController, "ethChainId", 1L);
        ReflectionTestUtils.setField(signController, "bscChainId", 56L);
        ReflectionTestUtils.setField(signController, "polygonChainId", 137L);
        ReflectionTestUtils.setField(signController, "arbChainId", 42161L);
        ReflectionTestUtils.setField(signController, "opChainId", 10L);
        ReflectionTestUtils.setField(signController, "baseChainId", 8453L);
        ReflectionTestUtils.setField(signController, "avaxChainId", 43114L);
        ReflectionTestUtils.setField(signController, "coldAdminToken", "unit-test-admin-token");
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (vault != null) {
            vault.lock();
        }
        if (keystoreFile != null) {
            Files.deleteIfExists(keystoreFile);
        }
        if (tempDir != null) {
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    void testKeystoreV3ZeroPlaintextDiskLockingAndAntiReplay() throws Exception {
        // 1. 验证落盘的 Keystore V3 文件不包含助记词、口令或任何明文主种子，且具备 PBKDF2 + AES-256-GCM 标准结构
        assertTrue(Files.exists(keystoreFile));
        String onDiskJson = Files.readString(keystoreFile, StandardCharsets.UTF_8);
        assertFalse(onDiskJson.contains("abandon"));
        assertFalse(onDiskJson.contains(TEST_PASSPHRASE));
        assertFalse(onDiskJson.contains("masterSeed"));
        JSONObject ksObj = JSONObject.parseObject(onDiskJson);
        assertEquals(3, ksObj.getIntValue("version"));
        assertEquals("aes-256-gcm", ksObj.getJSONObject("crypto").getString("cipher"));
        assertEquals("pbkdf2-hmac-sha512", ksObj.getJSONObject("crypto").getString("kdf"));
        assertEquals(210_000, ksObj.getJSONObject("crypto").getJSONObject("kdfparams").getIntValue("iterations"));

        // 2. 验证未授权管理员令牌拦截
        assertEquals(403, signController.unlockVault(null, Map.of("passphrase", "hacked-passphrase")).getCode());
        assertEquals(403, signController.unlockVault("bad-token", Map.of("passphrase", "hacked-passphrase")).getCode());

        // 3. 验证 lock() 内存擦除后拒绝任何派生与签名，错误口令解锁抛 SecurityException，正确口令恢复完全一致的 HD 地址
        String ethHotBefore = vault.getHotWalletAddress(Chain.ETH);
        assertNotNull(ethHotBefore);
        assertEquals(0, signController.lockVault("unit-test-admin-token").getCode());
        assertFalse(vault.isUnlocked());
        assertThrows(IllegalStateException.class, () -> vault.deriveNextDepositAddress(Chain.ETH));
        assertThrows(SecurityException.class, () -> vault.unlock("Wrong-Passphrase-123456!".toCharArray()));

        CommonResult<Map<String, String>> unlocked =
                signController.unlockVault("unit-test-admin-token", Map.of("passphrase", TEST_PASSPHRASE));
        assertEquals(0, unlocked.getCode());
        assertTrue(vault.isUnlocked());
        assertEquals(ethHotBefore, vault.getHotWalletAddress(Chain.ETH));

        // 4. 验证双层 RSA 冷签零私钥传输与一次性 Nonce 防重放拦截
        HdWalletDeriver.DerivedAddressMeta ethDeposit = vault.deriveNextDepositAddress(Chain.ETH);
        EvmRaw raw = EvmRaw.builder()
                .type(0)
                .chainId(1L)
                .nonce(BigInteger.ZERO)
                .fromAddress(ethDeposit.address())
                .toAddress(ethHotBefore)
                .gasPrice(BigInteger.valueOf(1_000_000_000L))
                .gasLimit(BigInteger.valueOf(21_000L))
                .value(BigInteger.valueOf(1000L))
                .build();
        var signedReq = CoolWalletFormatParam.formatParma(raw, Chain.ETH);
        CommonResult<String> signedTx = signController.signEth(signedReq);
        assertEquals(0, signedTx.getCode());
        SignedRawTransaction decoded = (SignedRawTransaction) TransactionDecoder.decode(signedTx.getData());
        assertTrue(ethDeposit.address().equalsIgnoreCase(decoded.getFrom()),
                "ECDSA ecrecover sender must match derived HD deposit address");
        assertThrows(SecurityException.class, () -> signController.signEth(signedReq));
    }

    @Test
    void testDeterministicBip44AndSlip10DerivationAcrossAll18Chains() throws Exception {
        assertEquals(18, Chain.values().length);

        // 使用独立第二个 Keystore 验证相同 BIP-39 助记词 + 口令在全部 18 条链上 100% 确定性重现同一地址
        Path secondDir = Files.createTempDirectory("wallet-cold-hd-repro");
        Path secondKs = secondDir.resolve("keystore.v3.json");
        ColdKeyVault secondVault = new ColdKeyVault();
        ReflectionTestUtils.setField(secondVault, "keystorePathConfig", secondKs.toString());
        secondVault.initializeNewVault(TEST_PASSPHRASE.toCharArray(), TEST_MNEMONIC);

        try {
            for (Chain chain : Chain.values()) {
                assertEquals(vault.getHotWalletAddress(chain), secondVault.getHotWalletAddress(chain),
                        "Deterministic HD hot wallet mismatch on " + chain);

                HdWalletDeriver.DerivedAddressMeta meta = secondVault.deriveNextDepositAddress(chain);
                assertNotNull(meta.address());
                assertTrue(meta.hdPath().startsWith("m/44'/"));
                assertEquals(16, meta.keyFingerprint().length());

                switch (chain) {
                    case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX -> {
                        assertTrue(meta.address().startsWith("0x"));
                        assertEquals(42, meta.address().length());
                    }
                    case TRX -> assertTrue(meta.address().startsWith("T"));
                    case BTC -> assertTrue(meta.address().startsWith("1"));
                    case LTC -> assertTrue(meta.address().startsWith("L"));
                    case DOGE -> assertTrue(meta.address().startsWith("D"));
                    case XRP -> assertTrue(meta.address().startsWith("r"));
                    case SOL -> assertEquals(32, Base58.decode(meta.address()).length);
                    case SUI, APT -> {
                        assertTrue(meta.address().startsWith("0x"));
                        assertEquals(66, meta.address().length());
                    }
                    case TON -> {
                        assertTrue(meta.address().startsWith("UQ"));
                        assertEquals(48, meta.address().length());
                    }
                    case FIL -> assertTrue(meta.address().startsWith("f1"));
                    case ALEO -> assertTrue(meta.address().startsWith("aleo1"));
                }
            }
        } finally {
            secondVault.lock();
            Files.deleteIfExists(secondKs);
            Files.deleteIfExists(secondDir);
        }
    }

    @Test
    void testAllEvmChainsZeroPrivateKeyOfflineSigning() throws Exception {
        Chain[] evmChains = {Chain.ETH, Chain.BNB, Chain.POLYGON, Chain.ARB, Chain.OP, Chain.BASE, Chain.AVAX};
        for (Chain chain : evmChains) {
            HdWalletDeriver.DerivedAddressMeta sender = vault.deriveNextDepositAddress(chain);
            String hotReceiver = vault.getHotWalletAddress(chain);
            EvmRaw raw = EvmRaw.builder()
                    .type(0)
                    .chainId(chain.getDefaultEvmChainId())
                    .nonce(BigInteger.ONE)
                    .fromAddress(sender.address())
                    .toAddress(hotReceiver)
                    .gasPrice(BigInteger.valueOf(20_000_000_000L))
                    .gasLimit(BigInteger.valueOf(21_000L))
                    .value(BigInteger.valueOf(100_000_000_000_000_000L))
                    .build();

            var req = CoolWalletFormatParam.formatParma(raw, chain);
            CommonResult<String> res = switch (chain) {
                case ETH -> signController.signEth(req);
                case BNB -> signController.signBsc(req);
                case POLYGON -> signController.signPolygon(req);
                case ARB -> signController.signArb(req);
                case OP -> signController.signOp(req);
                case BASE -> signController.signBase(req);
                case AVAX -> signController.signAvax(req);
                default -> throw new IllegalStateException();
            };
            assertEquals(0, res.getCode());
            assertTrue(res.getData().startsWith("0x"));
            SignedRawTransaction decoded = (SignedRawTransaction) TransactionDecoder.decode(res.getData());
            assertTrue(sender.address().equalsIgnoreCase(decoded.getFrom()));
        }
    }

    @Test
    void testNonEvmChainsZeroPrivateKeyOfflineSigning() {
        // 1. Solana Native SOL & SPL Token
        var solSender = vault.deriveNextDepositAddress(Chain.SOL);
        var solReceiver = vault.deriveNextDepositAddress(Chain.SOL);
        String blockhash = Base58.encode(new byte[32]);

        SolRaw solNative = SolRaw.builder()
                .type(0)
                .fromAddress(solSender.address())
                .toAddress(solReceiver.address())
                .amount(50_000_000L)
                .recentBlockhash(blockhash)
                .build();
        CommonResult<String> solRes = signController.signSol(CoolWalletFormatParam.formatParma(solNative, Chain.SOL));
        assertEquals(0, solRes.getCode());
        assertTrue(Base64.decode(solRes.getData()).length > 100);

        SolRaw splTx = SolRaw.builder()
                .type(1)
                .fromAddress(solSender.address())
                .toAddress(solReceiver.address())
                .mintAddress(solReceiver.address())
                .sourceTokenAccount(solSender.address())
                .destTokenAccount(solReceiver.address())
                .decimals(6)
                .amount(1_000_000L)
                .recentBlockhash(blockhash)
                .build();
        CommonResult<String> splRes = signController.signSol(CoolWalletFormatParam.formatParma(splTx, Chain.SOL));
        assertEquals(0, splRes.getCode());
        assertTrue(Base64.decode(splRes.getData()).length > 120);

        // 2. Sui Network (97-byte Ed25519 SerializedSignature)
        var suiSender = vault.deriveNextDepositAddress(Chain.SUI);
        MultiChainSignRaws.SuiRaw suiRaw = MultiChainSignRaws.SuiRaw.builder()
                .fromAddress(suiSender.address())
                .txBytesBase64(Base64.encode("sui-bcs-tx-data".getBytes(StandardCharsets.UTF_8)))
                .build();
        CommonResult<String> suiRes = signController.signSui(CoolWalletFormatParam.formatParma(suiRaw, Chain.SUI));
        assertEquals(0, suiRes.getCode());
        assertEquals(97, Base64.decode(suiRes.getData()).length);

        // 3. Aptos Move Ed25519
        var aptSender = vault.deriveNextDepositAddress(Chain.APT);
        MultiChainSignRaws.AptRaw aptRaw = MultiChainSignRaws.AptRaw.builder()
                .fromAddress(aptSender.address())
                .signingMessageHex("0x" + Hex.toHexString("aptos-raw-tx".getBytes(StandardCharsets.UTF_8)))
                .build();
        CommonResult<String> aptRes = signController.signApt(CoolWalletFormatParam.formatParma(aptRaw, Chain.APT));
        assertEquals(0, aptRes.getCode());
        JSONObject aptJson = JSONObject.parseObject(aptRes.getData());
        assertEquals("ed25519_signature", aptJson.getString("type"));
        assertEquals(130, aptJson.getString("signature").length());

        // 4. TON Wallet V4R2 Ed25519
        var tonSender = vault.deriveNextDepositAddress(Chain.TON);
        MultiChainSignRaws.TonRaw tonRaw = MultiChainSignRaws.TonRaw.builder()
                .fromAddress(tonSender.address())
                .toAddress(tonSender.address())
                .nanoAmount(1_000_000_000L)
                .seqno(1L)
                .validUntil(1900000000L)
                .build();
        CommonResult<String> tonRes = signController.signTon(CoolWalletFormatParam.formatParma(tonRaw, Chain.TON));
        assertEquals(0, tonRes.getCode());
        assertNotNull(JSONObject.parseObject(tonRes.getData()).getString("boc"));

        // 5. XRP Ledger
        var xrpSender = vault.deriveNextDepositAddress(Chain.XRP);
        MultiChainSignRaws.XrpRaw xrpRaw = MultiChainSignRaws.XrpRaw.builder()
                .fromAddress(xrpSender.address())
                .toAddress(xrpSender.address())
                .amountDrops(25_000_000L)
                .feeDrops(12L)
                .sequence(1L)
                .lastLedgerSequence(90000000L)
                .build();
        CommonResult<String> xrpRes = signController.signXrp(CoolWalletFormatParam.formatParma(xrpRaw, Chain.XRP));
        assertEquals(0, xrpRes.getCode());
        assertTrue(xrpRes.getData().length() >= 194);

        // 6. Litecoin & Dogecoin UTXO
        for (Chain utxoChain : new Chain[]{Chain.LTC, Chain.DOGE}) {
            var utxoSender = vault.deriveNextDepositAddress(utxoChain);
            MultiChainSignRaws.UtxoRaw utxoRaw = MultiChainSignRaws.UtxoRaw.builder()
                    .chain(utxoChain.name())
                    .fromAddress(utxoSender.address())
                    .toAddress(utxoSender.address())
                    .amountSat(100_000_000L)
                    .feeSat(10_000L)
                    .unsignedRawHex("01000000000000000000")
                    .build();
            CommonResult<String> utxoRes = signController.signUtxo(CoolWalletFormatParam.formatParma(utxoRaw, utxoChain));
            assertEquals(0, utxoRes.getCode());
            assertEquals(130, utxoRes.getData().length());
        }
    }
}
