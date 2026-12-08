package com.dhlyf.walletcold;

import cn.hutool.core.codec.Base58;
import cn.hutool.core.codec.Base64;
import cn.hutool.crypto.SecureUtil;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletcold.controller.ColdAddressController;
import com.dhlyf.walletcold.controller.ColdSignController;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletmodel.base.SpringContextUtil;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.web.req.cool.CoolWalletFormatParam;
import com.dhlyf.walletmodel.web.req.cool.EvmRaw;
import com.dhlyf.walletmodel.web.req.cool.MultiChainSignRaws;
import com.dhlyf.walletmodel.web.req.cool.SolRaw;
import org.bouncycastle.util.encoders.Hex;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 18 条主流公链地址密码学派生、AES-256 内存密钥保险箱与离线交易签名全链路单元测试
 */
class MultiChainColdWalletTest {

    private static ColdKeyVault vault;
    private static ColdSignController signController;

    @BeforeAll
    static void setUp() {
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
        vault.unlock("unit-test-master-secret");

        signController = new ColdSignController(vault);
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

    @Test
    void testSecurityDefensesVaultGcmAntiReplayAndUnlockAuth() throws Exception {
        // 1. /cold/vault/unlock 未授权拦截与合法令牌放行
        CommonResult<Boolean> denied = signController.unlockVault(null, java.util.Map.of("masterSecret", "hacked"));
        assertEquals(403, denied.getCode());
        CommonResult<Boolean> wrongToken = signController.unlockVault("bad-token", java.util.Map.of("masterSecret", "hacked"));
        assertEquals(403, wrongToken.getCode());
        CommonResult<Boolean> allowed = signController.unlockVault("unit-test-admin-token", java.util.Map.of("masterSecret", "unit-test-master-secret"));
        assertEquals(0, allowed.getCode());

        // 2. AES-256-GCM 随机 IV 语义安全与密文篡改完整性校验
        var ethPair = ColdAddressController.generateKeyPair(Chain.ETH);
        String c1 = vault.encryptPrivateKey(ethPair.privateKeyHex());
        String c2 = vault.encryptPrivateKey(ethPair.privateKeyHex());
        assertTrue(c1.startsWith("AESGCM:"));
        assertNotEquals(c1, c2, "AES-256-GCM must use unique random IV per encryption");
        assertEquals(ethPair.privateKeyHex(), vault.decryptPrivateKey(c1));
        String tampered = c1.substring(0, c1.length() - 4) + (c1.endsWith("AAAA") ? "BBBB" : "AAAA");
        assertThrows(SecurityException.class, () -> vault.decryptPrivateKey(tampered));

        // 3. 双层 RSA 冷签请求防重放拦截 (Nonce Anti-Replay)
        EvmRaw raw = EvmRaw.builder()
                .type(0)
                .chainId(1L)
                .nonce(BigInteger.ZERO)
                .gasPrice(BigInteger.valueOf(1_000_000_000L))
                .gasLimit(BigInteger.valueOf(21_000L))
                .toAddress(ethPair.address())
                .value(BigInteger.valueOf(1000L))
                .privateKey(c1)
                .build();
        var signedReq = CoolWalletFormatParam.formatParma(raw, Chain.ETH);
        assertEquals(0, signController.signEth(signedReq).getCode());
        assertThrows(SecurityException.class, () -> signController.signEth(signedReq));
    }

    @Test
    void testAll18ChainsAddressDerivationAndVaultEncryption() throws Exception {
        assertEquals(18, Chain.values().length);
        for (Chain chain : Chain.values()) {
            ColdAddressController.GeneratedPair pair = ColdAddressController.generateKeyPair(chain);
            assertNotNull(pair.address(), "Address null for " + chain);
            assertNotNull(pair.privateKeyHex(), "PrivateKey null for " + chain);

            String encrypted = vault.encryptPrivateKey(pair.privateKeyHex());
            assertTrue(encrypted.startsWith("AESGCM:"));
            assertEquals(pair.privateKeyHex(), vault.decryptPrivateKey(encrypted));

            switch (chain) {
                case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX -> {
                    assertTrue(pair.address().startsWith("0x"));
                    assertEquals(42, pair.address().length());
                }
                case TRX -> assertTrue(pair.address().startsWith("T"));
                case BTC -> assertTrue(pair.address().startsWith("1"));
                case LTC -> assertTrue(pair.address().startsWith("L"));
                case DOGE -> assertTrue(pair.address().startsWith("D"));
                case XRP -> assertTrue(pair.address().startsWith("r"));
                case SOL -> assertEquals(32, Base58.decode(pair.address()).length);
                case SUI, APT -> {
                    assertTrue(pair.address().startsWith("0x"));
                    assertEquals(66, pair.address().length());
                }
                case TON -> {
                    assertTrue(pair.address().startsWith("UQ"));
                    assertEquals(48, pair.address().length());
                }
                case FIL -> assertTrue(pair.address().startsWith("f1"));
                case ALEO -> assertTrue(pair.address().startsWith("aleo1"));
            }
        }
    }

    @Test
    void testAllEvmChainsOfflineSigning() throws Exception {
        Chain[] evmChains = {Chain.ETH, Chain.BNB, Chain.POLYGON, Chain.ARB, Chain.OP, Chain.BASE, Chain.AVAX};
        for (Chain chain : evmChains) {
            ColdAddressController.GeneratedPair sender = ColdAddressController.generateKeyPair(chain);
            ColdAddressController.GeneratedPair receiver = ColdAddressController.generateKeyPair(chain);
            EvmRaw raw = EvmRaw.builder()
                    .type(0)
                    .chainId(chain.getDefaultEvmChainId())
                    .nonce(BigInteger.ONE)
                    .gasPrice(BigInteger.valueOf(20_000_000_000L))
                    .gasLimit(BigInteger.valueOf(21_000L))
                    .toAddress(receiver.address())
                    .value(BigInteger.valueOf(100_000_000_000_000_000L))
                    .privateKey(vault.encryptPrivateKey(sender.privateKeyHex()))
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
            assertTrue(res.getData().length() > 100);
        }
    }

    @Test
    void testNonEvmChainsOfflineSigning() throws Exception {
        // 1. Solana Native SOL & SPL Token
        var solSender = ColdAddressController.generateKeyPair(Chain.SOL);
        var solReceiver = ColdAddressController.generateKeyPair(Chain.SOL);
        String blockhash = Base58.encode(new byte[32]);

        SolRaw solNative = SolRaw.builder()
                .type(0)
                .fromAddress(solSender.address())
                .toAddress(solReceiver.address())
                .amount(50_000_000L)
                .recentBlockhash(blockhash)
                .privateKey(vault.encryptPrivateKey(solSender.privateKeyHex()))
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
                .privateKey(vault.encryptPrivateKey(solSender.privateKeyHex()))
                .build();
        CommonResult<String> splRes = signController.signSol(CoolWalletFormatParam.formatParma(splTx, Chain.SOL));
        assertEquals(0, splRes.getCode());
        assertTrue(Base64.decode(splRes.getData()).length > 120);

        // 2. Sui Network (97-byte Ed25519 SerializedSignature)
        var suiPair = ColdAddressController.generateKeyPair(Chain.SUI);
        MultiChainSignRaws.SuiRaw suiRaw = MultiChainSignRaws.SuiRaw.builder()
                .txBytesBase64(Base64.encode("sui-bcs-tx-data".getBytes(StandardCharsets.UTF_8)))
                .privateKey(vault.encryptPrivateKey(suiPair.privateKeyHex()))
                .build();
        CommonResult<String> suiRes = signController.signSui(CoolWalletFormatParam.formatParma(suiRaw, Chain.SUI));
        assertEquals(0, suiRes.getCode());
        assertEquals(97, Base64.decode(suiRes.getData()).length);

        // 3. Aptos Move Ed25519
        var aptPair = ColdAddressController.generateKeyPair(Chain.APT);
        MultiChainSignRaws.AptRaw aptRaw = MultiChainSignRaws.AptRaw.builder()
                .signingMessageHex("0x" + Hex.toHexString("aptos-raw-tx".getBytes(StandardCharsets.UTF_8)))
                .privateKey(vault.encryptPrivateKey(aptPair.privateKeyHex()))
                .build();
        CommonResult<String> aptRes = signController.signApt(CoolWalletFormatParam.formatParma(aptRaw, Chain.APT));
        assertEquals(0, aptRes.getCode());
        JSONObject aptJson = JSONObject.parseObject(aptRes.getData());
        assertEquals("ed25519_signature", aptJson.getString("type"));
        assertEquals(130, aptJson.getString("signature").length());

        // 4. TON Wallet V4R2 Ed25519
        var tonPair = ColdAddressController.generateKeyPair(Chain.TON);
        MultiChainSignRaws.TonRaw tonRaw = MultiChainSignRaws.TonRaw.builder()
                .fromAddress(tonPair.address())
                .toAddress(tonPair.address())
                .nanoAmount(1_000_000_000L)
                .seqno(1L)
                .validUntil(1900000000L)
                .privateKey(vault.encryptPrivateKey(tonPair.privateKeyHex()))
                .build();
        CommonResult<String> tonRes = signController.signTon(CoolWalletFormatParam.formatParma(tonRaw, Chain.TON));
        assertEquals(0, tonRes.getCode());
        assertNotNull(JSONObject.parseObject(tonRes.getData()).getString("boc"));

        // 5. XRP Ledger
        var xrpPair = ColdAddressController.generateKeyPair(Chain.XRP);
        MultiChainSignRaws.XrpRaw xrpRaw = MultiChainSignRaws.XrpRaw.builder()
                .fromAddress(xrpPair.address())
                .toAddress(xrpPair.address())
                .amountDrops(25_000_000L)
                .feeDrops(12L)
                .sequence(1L)
                .lastLedgerSequence(90000000L)
                .privateKey(vault.encryptPrivateKey(xrpPair.privateKeyHex()))
                .build();
        CommonResult<String> xrpRes = signController.signXrp(CoolWalletFormatParam.formatParma(xrpRaw, Chain.XRP));
        assertEquals(0, xrpRes.getCode());
        assertTrue(xrpRes.getData().length() >= 194);

        // 6. Litecoin & Dogecoin UTXO
        for (Chain utxoChain : new Chain[]{Chain.LTC, Chain.DOGE}) {
            var utxoPair = ColdAddressController.generateKeyPair(utxoChain);
            MultiChainSignRaws.UtxoRaw utxoRaw = MultiChainSignRaws.UtxoRaw.builder()
                    .chain(utxoChain.name())
                    .fromAddress(utxoPair.address())
                    .toAddress(utxoPair.address())
                    .amountSat(100_000_000L)
                    .feeSat(10_000L)
                    .unsignedRawHex("01000000000000000000")
                    .privateKey(vault.encryptPrivateKey(utxoPair.privateKeyHex()))
                    .build();
            CommonResult<String> utxoRes = signController.signUtxo(CoolWalletFormatParam.formatParma(utxoRaw, utxoChain));
            assertEquals(0, utxoRes.getCode());
            assertEquals(130, utxoRes.getData().length());
        }
    }
}
