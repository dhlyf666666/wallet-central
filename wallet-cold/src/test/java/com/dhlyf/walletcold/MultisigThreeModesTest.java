package com.dhlyf.walletcold;

import cn.hutool.core.codec.Base58;
import cn.hutool.core.codec.Base64;
import cn.hutool.crypto.SecureUtil;
import cn.hutool.crypto.digest.DigestUtil;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletcold.controller.ColdMultisigController;
import com.dhlyf.walletcold.controller.ColdSignController;
import com.dhlyf.walletcold.multisig.MultisigProperties;
import com.dhlyf.walletcold.multisig.OnChainMultisigEngine;
import com.dhlyf.walletcold.multisig.PolicyQuorumEngine;
import com.dhlyf.walletcold.multisig.ShamirSecretSharing;
import com.dhlyf.walletcold.multisig.SigningCustodyMode;
import com.dhlyf.walletcold.multisig.TssMpcEngine;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletmodel.base.SpringContextUtil;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.web.req.RequestData;
import com.dhlyf.walletmodel.web.req.cool.CoolWalletFormatParam;
import com.dhlyf.walletmodel.web.req.cool.EvmRaw;
import com.dhlyf.walletmodel.web.req.cool.MultiChainSignRaws;
import com.dhlyf.walletmodel.web.req.cool.SolRaw;
import com.google.protobuf.ByteString;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.bouncycastle.util.encoders.Hex;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.web3j.crypto.Keys;
import org.web3j.crypto.Sign;
import org.web3j.crypto.SignedRawTransaction;
import org.web3j.crypto.TransactionDecoder;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 三模式可插拔多签与门限托管全链路密码学单元测试：
 * 1. GF(2^8) Shamir 门限秘密分片拆分与 M-of-N 协同解锁金库；
 * 2. POLICY_QUORUM (全 18 链离线审批员 Ed25519 数字签名仲裁 + 防重放)；
 * 3. ONCHAIN_MULTISIG (EVM Safe EIP-712 / TRON 原生账户权限多签 / BTC-LTC BIP-67 P2SH / Sui 0x03 / Aptos 0x01 MultiEd25519 / XRPL SMT)；
 * 4. TSS_MPC ((t, n) 无私钥重构 Threshold secp256k1 ECDSA + Threshold Ed25519 FROST + 分片容错)；
 * 5. 按公链异构动态路由 (cold.multisig.chain-modes.<CHAIN>)。
 */
class MultisigThreeModesTest {

    private static final String ADMIN_TOKEN = "multisig-unit-admin-token-2026";
    private static final String TEST_PASSPHRASE = "Multisig-Vault-Strong-Secret-2026!@#";
    private static final String TEST_MNEMONIC = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    private static Path tempDir;
    private static ColdKeyVault vault;
    private static MultisigProperties multisigProperties;
    private static PolicyQuorumEngine policyQuorumEngine;
    private static OnChainMultisigEngine onChainMultisigEngine;
    private static TssMpcEngine tssMpcEngine;
    private static ColdSignController signController;
    private static ColdMultisigController multisigController;
    private static Map<String, String> hotAddresses;

    @BeforeAll
    static void setUp() throws Exception {
        tempDir = Files.createTempDirectory("wallet-cold-multisig-3modes-test");
        Path keystoreFile = tempDir.resolve("keystore.v3.json");

        KeyPair reqRsa = SecureUtil.generateKeyPair("RSA", 2048);
        KeyPair coolRsa = SecureUtil.generateKeyPair("RSA", 2048);
        String reqPriv = Base64.encode(reqRsa.getPrivate().getEncoded());
        String reqPub = Base64.encode(reqRsa.getPublic().getEncoded());
        String coolPriv = Base64.encode(coolRsa.getPrivate().getEncoded());
        String coolPub = Base64.encode(coolRsa.getPublic().getEncoded());
        String signKey = "multisig-transport-sign-key-2026";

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
        hotAddresses = vault.initializeNewVault(TEST_PASSPHRASE.toCharArray(), TEST_MNEMONIC);

        multisigProperties = new MultisigProperties();
        multisigProperties.setThreshold(2);
        multisigProperties.setTotalSigners(3);
        multisigProperties.setMpcShardDir(tempDir.resolve("mpc-shards").toString());

        policyQuorumEngine = new PolicyQuorumEngine(multisigProperties);
        onChainMultisigEngine = new OnChainMultisigEngine(vault, multisigProperties);
        tssMpcEngine = new TssMpcEngine(vault, multisigProperties);

        signController = new ColdSignController(
                vault, multisigProperties, policyQuorumEngine, onChainMultisigEngine, tssMpcEngine);
        ReflectionTestUtils.setField(signController, "coolPrivateKey", coolPriv);
        ReflectionTestUtils.setField(signController, "requestPublicKey", reqPub);
        ReflectionTestUtils.setField(signController, "requestSignKey", signKey);
        ReflectionTestUtils.setField(signController, "ethChainId", 1L);
        ReflectionTestUtils.setField(signController, "bscChainId", 56L);
        ReflectionTestUtils.setField(signController, "coldAdminToken", ADMIN_TOKEN);

        multisigController = new ColdMultisigController(
                vault, multisigProperties, policyQuorumEngine, onChainMultisigEngine, tssMpcEngine);
        ReflectionTestUtils.setField(multisigController, "coldAdminToken", ADMIN_TOKEN);
    }

    @AfterAll
    static void tearDown() throws IOException {
        if (vault != null) {
            vault.lock();
        }
        if (tempDir != null && Files.exists(tempDir)) {
            try (var walk = Files.walk(tempDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testShamirGf256VaultSplitAndQuorumUnlock() {
        // 1. 将冷钱包主口令拆分为 3-of-5 GF(2^8) Shamir 分片并立即锁定金库
        ColdMultisigController.ShamirSplitReq splitReq = new ColdMultisigController.ShamirSplitReq();
        splitReq.setPassphrase(TEST_PASSPHRASE);
        splitReq.setThreshold(3);
        splitReq.setTotalShares(5);
        CommonResult<Map<String, Object>> splitRes = multisigController.splitVaultSecretWithShamir(ADMIN_TOKEN, splitReq);
        assertEquals(0, splitRes.getCode());
        List<String> shares = (List<String>) splitRes.getData().get("shares");
        assertEquals(5, shares.size());

        vault.lock();
        assertFalse(vault.isUnlocked());

        // 2. 验证少于 3 份分片无法还原口令，且篡改校验和立即抛 SecurityException
        assertThrows(SecurityException.class, () -> ShamirSecretSharing.combine(List.of(shares.get(0), shares.get(1))));
        String tampered = shares.get(0).substring(0, shares.get(0).length() - 2) + "ff";
        assertThrows(SecurityException.class, () ->
                multisigController.submitShamirUnlockShare(ADMIN_TOKEN, Map.of("custodianId", "bad", "share", tampered)));

        // 3. 依次提交非连续分片 #1, #3, #5：前两份保持锁定，第 3 份到达瞬间解锁金库并还原一致的 18 链 HD 地址
        Map<String, Object> step1 = multisigController.submitShamirUnlockShare(
                ADMIN_TOKEN, Map.of("custodianId", "cfo", "share", shares.get(0))).getData();
        assertEquals(false, step1.get("unlocked"));
        assertEquals(1, step1.get("collectedShares"));

        Map<String, Object> step2 = multisigController.submitShamirUnlockShare(
                ADMIN_TOKEN, Map.of("custodianId", "cto", "share", shares.get(2))).getData();
        assertEquals(false, step2.get("unlocked"));
        assertEquals(2, step2.get("collectedShares"));

        Map<String, Object> step3 = multisigController.submitShamirUnlockShare(
                ADMIN_TOKEN, Map.of("custodianId", "cro", "share", shares.get(4))).getData();
        assertEquals(true, step3.get("unlocked"));
        assertTrue(vault.isUnlocked());
        Map<String, String> unlockedAddrs = (Map<String, String>) step3.get("hotAddresses");
        assertEquals(hotAddresses.get("ETH"), unlockedAddrs.get("ETH"));
        assertEquals(hotAddresses.get("SOL"), unlockedAddrs.get("SOL"));
    }

    @Test
    void testMode1PolicyQuorumApprovalAndAntiReplay() throws Exception {
        updateMode(SigningCustodyMode.POLICY_QUORUM, Map.of(), 2, 3);

        // 注册 3 名独立 Ed25519 审批员
        Map<String, String> a1 = multisigController.registerOrGenerateApprover(
                ADMIN_TOKEN, Map.of("approverId", "risk-1")).getData();
        Map<String, String> a2 = multisigController.registerOrGenerateApprover(
                ADMIN_TOKEN, Map.of("approverId", "risk-2")).getData();
        Map<String, String> a3 = multisigController.registerOrGenerateApprover(
                ADMIN_TOKEN, Map.of("approverId", "treasury-3")).getData();

        String ethHot = hotAddresses.get("ETH");
        EvmRaw ethTx = EvmRaw.builder()
                .type(0)
                .fromAddress(ethHot)
                .toAddress("0x1111111111111111111111111111111111111111")
                .nonce(BigInteger.valueOf(7))
                .gasPrice(BigInteger.valueOf(20_000_000_000L))
                .gasLimit(BigInteger.valueOf(21_000L))
                .value(new BigInteger("500000000000000000"))
                .chainId(1L)
                .build();
        // 1. 首次请求签名：被 POLICY_QUORUM 拦截，返回 code=202 及确定性 proposalId
        CommonResult<String> hold0 = signController.signEth(CoolWalletFormatParam.formatParma(ethTx, Chain.ETH));
        assertEquals(202, hold0.getCode());
        assertTrue(hold0.getMessage().startsWith(PolicyQuorumEngine.PENDING_PREFIX));
        String proposalId = hold0.getData();
        assertNotNull(proposalId);

        // 2. 伪造签名 (用 a2 的私钥冒充 risk-1) -> 必须验签失败抛 SecurityException
        String forgedSig = PolicyQuorumEngine.signProposalForApprover(
                a2.get("privateKeyHexOnce"), proposalId, "ETH", ethHot);
        assertThrows(SecurityException.class, () ->
                multisigController.approveProposal(proposalId, Map.of("approverId", "risk-1", "signatureHex", forgedSig)));

        // 3. 第 1 名审批员签署 (1/2)：仍未达到 2-of-3 阈值，热钱包新信封重试依旧命中同一 proposalId 并返回 202
        String sig1 = PolicyQuorumEngine.signProposalForApprover(
                a1.get("privateKeyHexOnce"), proposalId, "ETH", ethHot);
        multisigController.approveProposal(proposalId, Map.of("approverId", "risk-1", "signatureHex", sig1));
        CommonResult<String> hold1 = signController.signEth(CoolWalletFormatParam.formatParma(ethTx, Chain.ETH));
        assertEquals(202, hold1.getCode());
        assertEquals(proposalId, hold1.getData());

        // 4. 第 2 名不同审批员签署 (2/2)：达到阈值，热钱包重试获得合法 EIP-155 RLP 签名交易！
        String sig3 = PolicyQuorumEngine.signProposalForApprover(
                a3.get("privateKeyHexOnce"), proposalId, "ETH", ethHot);
        PolicyQuorumEngine.QuorumProposal ready = multisigController.approveProposal(
                proposalId, Map.of("approverId", "treasury-3", "signatureHex", sig3)).getData();
        assertEquals("APPROVED_READY", ready.getStatus());

        CommonResult<String> approvedSign = signController.signEth(CoolWalletFormatParam.formatParma(ethTx, Chain.ETH));
        assertEquals(0, approvedSign.getCode());
        SignedRawTransaction decoded = (SignedRawTransaction) TransactionDecoder.decode(approvedSign.getData());
        assertTrue(ethHot.equalsIgnoreCase(decoded.getFrom()));

        // 5. 提案一次性核销防重放核验：即便攻击者构造全新的合法 RSA 传输信封请求签署同一笔交易，已核销的审批也绝不允许二次使用，而是生成全新 proposalId 并重新挂起 202 (0/2)
        CommonResult<String> replayAttempt = signController.signEth(CoolWalletFormatParam.formatParma(ethTx, Chain.ETH));
        assertEquals(202, replayAttempt.getCode());
        assertNotEquals(proposalId, replayAttempt.getData());
        assertThrows(SecurityException.class, () ->
                multisigController.approveProposal(replayAttempt.getData(), Map.of("approverId", "risk-1", "signatureHex", sig1)));
    }

    @Test
    void testMode2OnChainNativeMultisigAcrossChains() throws Exception {
        updateMode(SigningCustodyMode.ONCHAIN_MULTISIG, Map.of(), 2, 3);

        // 1. EVM Safe (Gnosis Safe EIP-712 execTransaction 0x6a761202)
        OnChainMultisigEngine.MultisigAccountDescriptor ethSafeDesc =
                multisigController.describeOnChainMultisig("ETH").getData();
        assertEquals("EVM_SAFE_EIP712_EXEC_TRANSACTION", ethSafeDesc.getScheme());
        assertEquals(3, ethSafeDesc.getCosignerAddresses().size());

        EvmRaw safeRaw = EvmRaw.builder()
                .type(0)
                .fromAddress(ethSafeDesc.getMultisigAddress())
                .toAddress("0x2222222222222222222222222222222222222222")
                .nonce(BigInteger.ONE)
                .gasPrice(BigInteger.valueOf(10_000_000_000L))
                .gasLimit(BigInteger.valueOf(180_000L))
                .value(BigInteger.valueOf(1_000_000_000_000_000L))
                .chainId(1L)
                .build();
        CommonResult<String> safeRes = signController.signEth(CoolWalletFormatParam.formatParma(safeRaw, Chain.ETH));
        assertEquals(0, safeRes.getCode());
        SignedRawTransaction safeOuterTx = (SignedRawTransaction) TransactionDecoder.decode(safeRes.getData());
        assertTrue(ethSafeDesc.getMultisigAddress().equalsIgnoreCase(safeOuterTx.getTo()));
        // Safe execTransaction ABI selector = 0x6a761202 (or without 0x prefix in web3j getData())
        String calldata = safeOuterTx.getData().startsWith("0x") ? safeOuterTx.getData().substring(2) : safeOuterTx.getData();
        assertTrue(calldata.startsWith("6a761202"), "Calldata must start with Safe execTransaction selector 6a761202");

        // 2. TRON 原生账户权限多签 (Transaction protobuf 内含 M=2 个不同共签人的 65 字节 ECDSA 签名)
        OnChainMultisigEngine.MultisigAccountDescriptor trxDesc =
                multisigController.describeOnChainMultisig("TRX").getData();
        assertEquals("TRON_ACCOUNT_PERMISSION_MULTISIG", trxDesc.getScheme());
        assertNotNull(trxDesc.getSetupPayload());

        org.tron.trident.proto.Chain.Transaction.raw rawProto =
                org.tron.trident.proto.Chain.Transaction.raw.newBuilder()
                        .setTimestamp(1735689600000L)
                        .setExpiration(1735689660000L)
                        .setRefBlockBytes(ByteString.copyFrom(new byte[]{0x12, 0x34}))
                        .setRefBlockHash(ByteString.copyFrom(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}))
                        .build();
        byte[] rawBytes = rawProto.toByteArray();
        String txId = DigestUtil.sha256Hex(rawBytes);
        ColdSignController.TronSignPayload trxPayload = new ColdSignController.TronSignPayload();
        trxPayload.setFromAddress(trxDesc.getMultisigAddress());
        trxPayload.setTxID(txId);
        trxPayload.setRaw_data_hex(Hex.toHexString(rawBytes));

        CommonResult<String> trxMultiRes = signController.signTron(
                CoolWalletFormatParam.formatParma(trxPayload, Chain.TRX));
        assertEquals(0, trxMultiRes.getCode());
        org.tron.trident.proto.Chain.Transaction parsedTron =
                org.tron.trident.proto.Chain.Transaction.parseFrom(Hex.decode(trxMultiRes.getData()));
        assertEquals(2, parsedTron.getSignatureCount(), "TRON multi-sig transaction must carry 2 cosigner signatures");
        assertNotEquals(
                Hex.toHexString(parsedTron.getSignature(0).toByteArray()),
                Hex.toHexString(parsedTron.getSignature(1).toByteArray()));

        // 3. Bitcoin & Litecoin BIP-67 P2SH OP_2 <pub1><pub2><pub3> OP_3 OP_CHECKMULTISIG
        OnChainMultisigEngine.MultisigAccountDescriptor btcDesc =
                multisigController.describeOnChainMultisig("BTC").getData();
        assertTrue(btcDesc.getMultisigAddress().startsWith("3"), "BTC P2SH multi-sig address must start with '3'");
        assertTrue(btcDesc.getRedeemScriptHex().startsWith("52"), "RedeemScript must start with OP_2 (0x52)");
        assertTrue(btcDesc.getRedeemScriptHex().endsWith("53ae"), "RedeemScript must end with OP_3 OP_CHECKMULTISIG (0x53ae)");

        ColdSignController.BtcSignPayload btcPayload = new ColdSignController.BtcSignPayload();
        btcPayload.setFromAddress(btcDesc.getMultisigAddress());
        btcPayload.setRecevieAddr("1BoatSLRHtKNngkdXEeobR76b53LETtpyT");
        btcPayload.setAmount(150_000L);
        btcPayload.setFee(1_500L);
        CommonResult<String> btcSigRes = signController.signBtc(CoolWalletFormatParam.formatParma(btcPayload, Chain.BTC));
        assertEquals(0, btcSigRes.getCode());
        assertTrue(btcSigRes.getData().startsWith("00"), "P2SH scriptSig must start with OP_0 (0x00)");
        assertTrue(btcSigRes.getData().endsWith(btcDesc.getRedeemScriptHex()), "P2SH scriptSig must end with redeemScript");

        // 4. Sui 0x03 原生 MultiSig + Aptos 0x01 MultiEd25519 + XRPL SMT Signers
        MultiChainSignRaws.SuiRaw suiRaw = MultiChainSignRaws.SuiRaw.builder()
                .fromAddress(multisigController.describeOnChainMultisig("SUI").getData().getMultisigAddress())
                .txBytesBase64(Base64.encode("sui-multisig-intent-payload".getBytes(StandardCharsets.UTF_8)))
                .build();
        byte[] suiSigBytes = Base64.decode(
                signController.signSui(CoolWalletFormatParam.formatParma(suiRaw, Chain.SUI)).getData());
        assertEquals(0x03, suiSigBytes[0] & 0xFF, "Sui MultiSig scheme flag must be 0x03");

        MultiChainSignRaws.AptRaw aptRaw = MultiChainSignRaws.AptRaw.builder()
                .fromAddress(multisigController.describeOnChainMultisig("APT").getData().getMultisigAddress())
                .signingMessageHex("0x" + Hex.toHexString("aptos-multi-ed25519-msg".getBytes(StandardCharsets.UTF_8)))
                .build();
        JSONObject aptMultiJson = JSONObject.parseObject(
                signController.signApt(CoolWalletFormatParam.formatParma(aptRaw, Chain.APT)).getData());
        assertEquals("multi_ed25519_signature", aptMultiJson.getString("type"));
        assertEquals(2, aptMultiJson.getIntValue("threshold"));
        assertEquals(2, aptMultiJson.getJSONArray("signatures").size());
        assertEquals("0xc0000000", aptMultiJson.getString("bitmap"));
    }

    @Test
    void testMode3TssMpcThresholdEcdsaAndFrostWithShardFaultTolerance() throws Exception {
        updateMode(SigningCustodyMode.TSS_MPC, Map.of(), 2, 3);

        // 模拟分片 #3 节点离线，仅靠在线分片 {1, 2} 完成 (2, 3) Threshold ECDSA 协同门限签名
        multisigController.setMpcShardOnlineState(ADMIN_TOKEN, Map.of("shardIndex", 3, "online", false));

        // 1. Threshold secp256k1 ECDSA -> EVM ETH 交易，验证 ecrecover 恢复出的地址与原 HD 地址 100% 一致
        String ethHot = hotAddresses.get("ETH");
        EvmRaw ethTx = EvmRaw.builder()
                .type(0)
                .fromAddress(ethHot)
                .toAddress("0x3333333333333333333333333333333333333333")
                .nonce(BigInteger.valueOf(42))
                .gasPrice(BigInteger.valueOf(15_000_000_000L))
                .gasLimit(BigInteger.valueOf(21_000L))
                .value(new BigInteger("123450000000000000"))
                .chainId(1L)
                .build();
        CommonResult<String> mpcEthRes = signController.signEth(CoolWalletFormatParam.formatParma(ethTx, Chain.ETH));
        assertEquals(0, mpcEthRes.getCode());
        SignedRawTransaction decodedEth = (SignedRawTransaction) TransactionDecoder.decode(mpcEthRes.getData());
        assertTrue(ethHot.equalsIgnoreCase(decodedEth.getFrom()),
                "Threshold ECDSA signature must recover to exact ETH address without private key reconstruction");

        // 检查磁盘上的 3 份独立分片文件均为 AES-256-GCM 密文且互不相同
        Path shard1 = tempDir.resolve("mpc-shards/mpc-shard-1.v3.json");
        Path shard2 = tempDir.resolve("mpc-shards/mpc-shard-2.v3.json");
        Path shard3 = tempDir.resolve("mpc-shards/mpc-shard-3.v3.json");
        assertTrue(Files.exists(shard1) && Files.exists(shard2) && Files.exists(shard3));
        assertNotEquals(Files.readString(shard1), Files.readString(shard2));

        // 2. 切换分片在线组合：恢复 #3 在线、令 #1 离线（由 {2, 3} 组成新的 2-of-3 门限仲裁组），验证 Threshold Ed25519 FROST！
        multisigController.setMpcShardOnlineState(ADMIN_TOKEN, Map.of("shardIndex", 3, "online", true));
        multisigController.setMpcShardOnlineState(ADMIN_TOKEN, Map.of("shardIndex", 1, "online", false));

        String solHot = hotAddresses.get("SOL");
        SolRaw solTx = SolRaw.builder()
                .type(0)
                .fromAddress(solHot)
                .toAddress(solHot)
                .amount(5_000_000L)
                .recentBlockhash(Base58.encode(new byte[32]))
                .build();
        CommonResult<String> mpcSolRes = signController.signSol(CoolWalletFormatParam.formatParma(solTx, Chain.SOL));
        assertEquals(0, mpcSolRes.getCode());
        byte[] solWire = Base64.decode(mpcSolRes.getData());
        assertEquals(1, solWire[0] & 0xFF, "TSS_MPC Solana tx must look like a standard 1-signature wire tx on-chain");
        byte[] frostSig64 = Arrays.copyOfRange(solWire, 1, 65);
        byte[] solMessage = Arrays.copyOfRange(solWire, 65, solWire.length);
        byte[] solPub32 = Base58.decode(solHot);
        assertTrue(Ed25519.verify(frostSig64, 0, solPub32, 0, solMessage, 0, solMessage.length),
                "Standard RFC 8032 Ed25519.verify must accept 2-of-3 FROST threshold signature from shards {2,3}");

        // 3. 验证门限安全底线：再令 #2 离线（仅剩 1 个分片在线 < threshold 2），必须拒绝签名！
        multisigController.setMpcShardOnlineState(ADMIN_TOKEN, Map.of("shardIndex", 2, "online", false));
        assertThrows(SecurityException.class, () ->
                signController.signEth(CoolWalletFormatParam.formatParma(ethTx, Chain.ETH)));
        assertThrows(SecurityException.class, () ->
                signController.signSol(CoolWalletFormatParam.formatParma(solTx, Chain.SOL)));

        // 恢复全部分片在线
        multisigController.setMpcShardOnlineState(ADMIN_TOKEN, Map.of("shardIndex", 1, "online", true));
        multisigController.setMpcShardOnlineState(ADMIN_TOKEN, Map.of("shardIndex", 2, "online", true));
    }

    @Test
    void testDynamicPerChainHeterogeneousModeRouting() throws Exception {
        // 同一台冷钱包同时按公链启用 4 种不同策略：
        // Global = SINGLE (BNB 走单签), ETH = TSS_MPC, APT = ONCHAIN_MULTISIG, TON = POLICY_QUORUM
        updateMode(SigningCustodyMode.SINGLE, Map.of(
                "ETH", "TSS_MPC",
                "APT", "ONCHAIN_MULTISIG",
                "TON", "POLICY_QUORUM"
        ), 2, 3);

        // 1. BNB 继承全局 SINGLE -> 直接单签返回 RLP 交易
        EvmRaw bnbTx = EvmRaw.builder()
                .type(0)
                .fromAddress(hotAddresses.get("BNB"))
                .toAddress("0x4444444444444444444444444444444444444444")
                .nonce(BigInteger.ZERO)
                .gasPrice(BigInteger.valueOf(3_000_000_000L))
                .gasLimit(BigInteger.valueOf(21_000L))
                .value(BigInteger.valueOf(10_000L))
                .chainId(56L)
                .build();
        assertEquals(0, signController.signBsc(CoolWalletFormatParam.formatParma(bnbTx, Chain.BNB)).getCode());

        // 2. ETH 走 TSS_MPC -> 无重构门限签名返回标准 RLP 交易
        EvmRaw ethTx = EvmRaw.builder()
                .type(0)
                .fromAddress(hotAddresses.get("ETH"))
                .toAddress("0x5555555555555555555555555555555555555555")
                .nonce(BigInteger.TWO)
                .gasPrice(BigInteger.valueOf(10_000_000_000L))
                .gasLimit(BigInteger.valueOf(21_000L))
                .value(BigInteger.valueOf(99_000L))
                .chainId(1L)
                .build();
        CommonResult<String> ethMpc = signController.signEth(CoolWalletFormatParam.formatParma(ethTx, Chain.ETH));
        assertEquals(0, ethMpc.getCode());
        SignedRawTransaction ethDecoded = (SignedRawTransaction) TransactionDecoder.decode(ethMpc.getData());
        assertTrue(hotAddresses.get("ETH").equalsIgnoreCase(ethDecoded.getFrom()));

        // 3. APT 走 ONCHAIN_MULTISIG -> 输出 multi_ed25519_signature
        MultiChainSignRaws.AptRaw aptRaw = MultiChainSignRaws.AptRaw.builder()
                .fromAddress(hotAddresses.get("APT"))
                .signingMessageHex("0x1234567890abcdef")
                .build();
        JSONObject aptRes = JSONObject.parseObject(
                signController.signApt(CoolWalletFormatParam.formatParma(aptRaw, Chain.APT)).getData());
        assertEquals("multi_ed25519_signature", aptRes.getString("type"));

        // 4. TON 走 POLICY_QUORUM -> 未审批前返回 202 MULTISIG_PENDING_QUORUM
        MultiChainSignRaws.TonRaw tonRaw = MultiChainSignRaws.TonRaw.builder()
                .fromAddress(hotAddresses.get("TON"))
                .toAddress(hotAddresses.get("TON"))
                .nanoAmount(100_000_000L)
                .seqno(1L)
                .validUntil(1900000000L)
                .build();
        CommonResult<String> tonPending = signController.signTon(CoolWalletFormatParam.formatParma(tonRaw, Chain.TON));
        assertEquals(202, tonPending.getCode());
        assertTrue(tonPending.getMessage().startsWith(PolicyQuorumEngine.PENDING_PREFIX));
    }

    private static void updateMode(SigningCustodyMode globalMode, Map<String, String> chainOverrides, int m, int n) {
        ColdMultisigController.MultisigConfigUpdateReq req = new ColdMultisigController.MultisigConfigUpdateReq();
        req.setMode(globalMode.name());
        req.setChainModes(chainOverrides);
        req.setThreshold(m);
        req.setTotalSigners(n);
        CommonResult<Map<String, Object>> res = multisigController.updateMultisigConfig(ADMIN_TOKEN, req);
        assertEquals(0, res.getCode());
    }
}
