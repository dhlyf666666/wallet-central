package com.dhlyf.walletcold.controller;

import cn.hutool.core.codec.Base58;
import cn.hutool.core.codec.Base64;
import cn.hutool.crypto.digest.DigestUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletcold.multisig.MultisigProperties;
import com.dhlyf.walletcold.multisig.OnChainMultisigEngine;
import com.dhlyf.walletcold.multisig.PolicyQuorumEngine;
import com.dhlyf.walletcold.multisig.SigningCustodyMode;
import com.dhlyf.walletcold.multisig.TssMpcEngine;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletcold.security.HdWalletDeriver;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.web.req.RequestData;
import com.dhlyf.walletmodel.web.req.cool.CoolWalletFormatParam;
import com.dhlyf.walletmodel.web.req.cool.EvmRaw;
import com.dhlyf.walletmodel.web.req.cool.MultiChainSignRaws;
import com.dhlyf.walletmodel.web.req.cool.SolRaw;
import com.google.protobuf.ByteString;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.utils.Numeric;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 冷钱包 18 链离线交易签名与可插拔多签托管调度控制器：
 * 支持全局 (cold.multisig.mode) 或按链 (cold.multisig.chain-modes.<CHAIN>) 动态路由至 4 种签名托管策略：
 * 1. SINGLE           : 1-of-1 Keystore V3 (PBKDF2-HMAC-SHA512 + AES-256-GCM) + BIP-32/SLIP-0010 HD 瞬态派生单签；
 * 2. POLICY_QUORUM    : GF(2^8) Shamir 分片金库 + 全 18 链 M-of-N 风控审批员 Ed25519 数字签名仲裁放行（零额外链上 Gas）；
 * 3. ONCHAIN_MULTISIG : 链上原生/智能合约多签（EVM Safe EIP-712 / TRON 账户权限多签 / BTC-LTC-DOGE BIP-67 P2SH / Sui 0x03 / Aptos 0x01 / XRPL SMT）；
 * 4. TSS_MPC          : (t, n) 无私钥重构门限密码学签名（Threshold secp256k1 ECDSA + Threshold Ed25519 FROST）。
 */
@RestController
@Slf4j
@RequiredArgsConstructor
public class ColdSignController {

    private static final String SPL_TOKEN_PROGRAM_ID = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";

    private final ColdKeyVault coldKeyVault;
    private final MultisigProperties multisigProperties;
    private final PolicyQuorumEngine policyQuorumEngine;
    private final OnChainMultisigEngine onChainMultisigEngine;
    private final TssMpcEngine tssMpcEngine;

    @Value("${COOL_PRIVATE_KEY}")
    private String coolPrivateKey;

    @Value("${REQUEST_PUBLIC_KEY}")
    private String requestPublicKey;

    @Value("${REQUEST_MD5_SIGN_KEY}")
    private String requestSignKey;

    @Value("${cold.eth.chain-id:31337}")
    private long ethChainId;

    @Value("${cold.bsc.chain-id:56}")
    private long bscChainId;

    @Value("${cold.polygon.chain-id:137}")
    private long polygonChainId;

    @Value("${cold.arb.chain-id:42161}")
    private long arbChainId;

    @Value("${cold.op.chain-id:10}")
    private long opChainId;

    @Value("${cold.base.chain-id:8453}")
    private long baseChainId;

    @Value("${cold.avax.chain-id:43114}")
    private long avaxChainId;

    @Value("${cold.admin-token:}")
    private String coldAdminToken;

    // ==================== Keystore V3 密封金库生命周期接口 ====================

    @GetMapping("/cold/vault/status")
    public CommonResult<Map<String, Object>> vaultStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("keystoreVersion", 3);
        status.put("kdf", "PBKDF2-HMAC-SHA512 (210000 iterations)");
        status.put("cipher", "AES-256-GCM");
        status.put("hdStandard", "BIP-32 / BIP-44 (secp256k1) & SLIP-0010 (Ed25519)");
        status.put("initialized", coldKeyVault.isInitialized());
        status.put("unlocked", coldKeyVault.isUnlocked());
        status.put("multisigMode", multisigProperties.getMode());
        status.put("multisigThreshold", multisigProperties.getThreshold() + "-of-" + multisigProperties.getTotalSigners());
        status.put("chainModes", multisigProperties.getChainModes());
        status.put("hotAddresses", coldKeyVault.getHotAddressesSnapshot());
        return CommonResult.success(status);
    }

    @PostMapping("/cold/vault/init")
    public CommonResult<Map<String, String>> initVault(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, String> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        String passphrase = firstNonBlank(body.get("passphrase"), body.get("masterSecret"));
        String mnemonic = body.get("mnemonic");
        char[] passChars = passphrase == null ? new char[0] : passphrase.trim().toCharArray();
        try {
            Map<String, String> hotAddresses = coldKeyVault.initializeNewVault(passChars, mnemonic);
            return new CommonResult<>(0, "success", hotAddresses);
        } finally {
            Arrays.fill(passChars, '\0');
        }
    }

    @PostMapping("/cold/vault/unlock")
    public CommonResult<Map<String, String>> unlockVault(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, String> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        String passphrase = firstNonBlank(body.get("passphrase"), body.get("masterSecret"));
        Map<String, String> hotAddresses = coldKeyVault.unlockOrInitialize(passphrase);
        return new CommonResult<>(0, "success", hotAddresses);
    }

    @PostMapping("/cold/vault/lock")
    public CommonResult<Boolean> lockVault(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        coldKeyVault.lock();
        return new CommonResult<>(0, "success", true);
    }

    @PostMapping("/cold/vault/import-key")
    public CommonResult<Map<String, String>> importExternalKey(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, Object> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        Chain chain = Chain.valueOf(String.valueOf(body.get("chainType")).trim().toUpperCase());
        String keyHex = String.valueOf(body.get("privateKeyHex"));
        boolean setAsHot = Boolean.parseBoolean(String.valueOf(body.getOrDefault("setAsHotWallet", "true")));
        HdWalletDeriver.DerivedAddressMeta meta = coldKeyVault.importExternalKey(chain, keyHex, setAsHot);
        body.remove("privateKeyHex");
        Map<String, String> resp = new LinkedHashMap<>();
        resp.put("chainType", chain.name());
        resp.put("address", meta.address());
        resp.put("keyFingerprint", meta.keyFingerprint());
        return new CommonResult<>(0, "success", resp);
    }

    private boolean isAdminAuthorized(String providedToken) {
        if (!StringUtils.hasText(coldAdminToken) || !StringUtils.hasText(providedToken)) {
            log.warn("[COLD_SECURITY] 拒绝未授权的冷钱包金库管理请求");
            return false;
        }
        boolean ok = MessageDigest.isEqual(
                coldAdminToken.trim().getBytes(StandardCharsets.UTF_8),
                providedToken.trim().getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            log.warn("[COLD_SECURITY] 拒绝无效管理员令牌的冷钱包金库管理请求");
        }
        return ok;
    }

    // ==================== EVM 系公链离线签名 ====================

    @PostMapping("/sign/eth")
    public CommonResult<String> signEth(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> signEvm(requestData, Chain.ETH, ethChainId));
    }

    @PostMapping("/sign/bsc")
    public CommonResult<String> signBsc(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> signEvm(requestData, Chain.BNB, bscChainId));
    }

    @PostMapping("/sign/polygon")
    public CommonResult<String> signPolygon(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> signEvm(requestData, Chain.POLYGON, polygonChainId));
    }

    @PostMapping("/sign/arb")
    public CommonResult<String> signArb(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> signEvm(requestData, Chain.ARB, arbChainId));
    }

    @PostMapping("/sign/op")
    public CommonResult<String> signOp(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> signEvm(requestData, Chain.OP, opChainId));
    }

    @PostMapping("/sign/base")
    public CommonResult<String> signBase(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> signEvm(requestData, Chain.BASE, baseChainId));
    }

    @PostMapping("/sign/avax")
    public CommonResult<String> signAvax(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> signEvm(requestData, Chain.AVAX, avaxChainId));
    }

    @PostMapping("/sign/evm")
    public CommonResult<String> signGenericEvm(@RequestBody RequestData<?> requestData) {
        Chain target = requestData.getChain() != null ? requestData.getChain() : Chain.ETH;
        return executeSign(() -> signEvm(requestData, target, ethChainId));
    }

    // ==================== TRON 离线签名 ====================

    @PostMapping({"/sign/trx", "/sign/trc20"})
    public CommonResult<String> signTron(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            TronSignPayload payload = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, TronSignPayload.class
            );
            String signerAddr = firstNonBlank(payload.getFromAddress(), payload.getAddress());
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.TRX);

            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                return onChainMultisigEngine.signTronMultisig(payload.getTxID(), payload.getRaw_data_hex());
            }
            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                String contractFingerprint = extractTronContractIntent(payload.getRaw_data_hex());
                policyQuorumEngine.enforceQuorumOrThrow(Chain.TRX, signerAddr, "TRON_CONTRACT", "TRX/TRC20", contractFingerprint);
            }
            if (mode == SigningCustodyMode.TSS_MPC) {
                Sign.SignatureData sigData = tssMpcEngine.thresholdSignSecp256k1Digest(
                        Chain.TRX, signerAddr, Hex.decode(payload.getTxID()));
                String signedHex = assembleTronSignedTxHex(payload.getRaw_data_hex(), toRecoverable65Bytes(sigData));
                log.info("[COLD_SIGN_TRON][TSS_MPC] from={}, txID={} 门限签名完成", signerAddr, payload.getTxID());
                return signedHex;
            }

            String signedHex = coldKeyVault.withSigningKey(Chain.TRX, signerAddr, keyBytes -> {
                ECKeyPair ecKeyPair = ECKeyPair.create(new BigInteger(1, keyBytes));
                byte[] txIdBytes = Hex.decode(payload.getTxID());
                Sign.SignatureData sigData = Sign.signMessage(txIdBytes, ecKeyPair, false);
                return assembleTronSignedTxHex(payload.getRaw_data_hex(), toRecoverable65Bytes(sigData));
            });
            log.info("[COLD_SIGN_TRON][{}] from={}, txID={} 离线签名完成", mode, signerAddr, payload.getTxID());
            return signedHex;
        });
    }

    // ==================== Solana (SVM / SPL Token) Ed25519 离线签名 ====================

    @PostMapping("/sign/sol")
    public CommonResult<String> signSol(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            SolRaw raw = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, SolRaw.class
            );
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.SOL);
            String target = Integer.valueOf(1).equals(raw.getType()) ? raw.getDestTokenAccount() : raw.getToAddress();

            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                String intent = raw.getType() + "|" + target + "|" + raw.getMintAddress() + "|" + raw.getAmount();
                policyQuorumEngine.enforceQuorumOrThrow(
                        Chain.SOL, raw.getFromAddress(), target, String.valueOf(raw.getAmount()), intent);
            }
            if (mode == SigningCustodyMode.TSS_MPC) {
                byte[] fromPub32 = tssMpcEngine.getMpcPublicKeyBytes(Chain.SOL, raw.getFromAddress());
                byte[] messageBytes = buildSolanaMessageBytes(raw, fromPub32);
                byte[] sig64 = tssMpcEngine.thresholdSignEd25519Frost(Chain.SOL, raw.getFromAddress(), messageBytes);
                String wireBase64 = encodeSolanaSingleSigWire(sig64, messageBytes);
                log.info("[COLD_SIGN_SOL][TSS_MPC] from={}, amount={} FROST 门限签名完成", raw.getFromAddress(), raw.getAmount());
                return wireBase64;
            }
            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                return signSolanaMultiSignerWire(raw);
            }

            String wireBase64 = coldKeyVault.withSigningKey(Chain.SOL, raw.getFromAddress(), keyBytes -> {
                Ed25519PrivateKeyParameters privKey = new Ed25519PrivateKeyParameters(padOrTrim32(keyBytes), 0);
                byte[] fromPub32 = privKey.generatePublicKey().getEncoded();
                byte[] messageBytes = buildSolanaMessageBytes(raw, fromPub32);
                byte[] sig64 = ed25519Sign(privKey, messageBytes);
                return encodeSolanaSingleSigWire(sig64, messageBytes);
            });
            log.info("[COLD_SIGN_SOL][{}] from={}, type={}, amount={} 离线签名完成",
                    mode, raw.getFromAddress(), raw.getType(), raw.getAmount());
            return wireBase64;
        });
    }

    // ==================== Sui Network (Intent + Blake2b-256 + Ed25519) 离线签名 ====================

    @PostMapping("/sign/sui")
    public CommonResult<String> signSui(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            MultiChainSignRaws.SuiRaw raw = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.SuiRaw.class
            );
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.SUI);
            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                return onChainMultisigEngine.signSuiNativeMultisig(raw.getTxBytesBase64());
            }
            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                policyQuorumEngine.enforceQuorumOrThrow(Chain.SUI, raw.getFromAddress(), "SUI_TX", "SUI",
                        DigestUtil.sha256Hex(raw.getTxBytesBase64()));
            }
            byte[] digest32 = computeSuiIntentDigest(raw.getTxBytesBase64());
            if (mode == SigningCustodyMode.TSS_MPC) {
                byte[] pub32 = tssMpcEngine.getMpcPublicKeyBytes(Chain.SUI, raw.getFromAddress());
                byte[] sig64 = tssMpcEngine.thresholdSignEd25519Frost(Chain.SUI, raw.getFromAddress(), digest32);
                return encodeSuiEd25519Signature(sig64, pub32);
            }

            String sigBase64 = coldKeyVault.withSigningKey(Chain.SUI, raw.getFromAddress(), keyBytes -> {
                Ed25519PrivateKeyParameters privKey = new Ed25519PrivateKeyParameters(padOrTrim32(keyBytes), 0);
                byte[] pub32 = privKey.generatePublicKey().getEncoded();
                byte[] sig64 = ed25519Sign(privKey, digest32);
                return encodeSuiEd25519Signature(sig64, pub32);
            });
            log.info("[COLD_SIGN_SUI][{}] from={} Sui 离线签名完成", mode, raw.getFromAddress());
            return sigBase64;
        });
    }

    // ==================== Aptos (Move Ed25519) 离线签名 ====================

    @PostMapping("/sign/apt")
    public CommonResult<String> signApt(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            MultiChainSignRaws.AptRaw raw = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.AptRaw.class
            );
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.APT);
            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                return onChainMultisigEngine.signAptosMultiEd25519(raw.getSigningMessageHex());
            }
            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                policyQuorumEngine.enforceQuorumOrThrow(Chain.APT, raw.getFromAddress(), "APTOS_TX", "APT",
                        DigestUtil.sha256Hex(raw.getSigningMessageHex()));
            }
            byte[] signingMsg = Numeric.hexStringToByteArray(raw.getSigningMessageHex());
            if (mode == SigningCustodyMode.TSS_MPC) {
                byte[] pub32 = tssMpcEngine.getMpcPublicKeyBytes(Chain.APT, raw.getFromAddress());
                byte[] sig64 = tssMpcEngine.thresholdSignEd25519Frost(Chain.APT, raw.getFromAddress(), signingMsg);
                return buildAptosSingleSigJson(pub32, sig64);
            }

            String aptSigJson = coldKeyVault.withSigningKey(Chain.APT, raw.getFromAddress(), keyBytes -> {
                Ed25519PrivateKeyParameters privKey = new Ed25519PrivateKeyParameters(padOrTrim32(keyBytes), 0);
                byte[] pub32 = privKey.generatePublicKey().getEncoded();
                byte[] sig64 = ed25519Sign(privKey, signingMsg);
                return buildAptosSingleSigJson(pub32, sig64);
            });
            log.info("[COLD_SIGN_APT][{}] from={} Aptos 离线签名完成", mode, raw.getFromAddress());
            return aptSigJson;
        });
    }

    // ==================== TON (The Open Network Ed25519) 离线签名 ====================

    @PostMapping("/sign/ton")
    public CommonResult<String> signTon(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            MultiChainSignRaws.TonRaw raw = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.TonRaw.class
            );
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.TON);
            byte[] cellHash32 = resolveTonCellHash(raw);

            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                String intent = raw.getToAddress() + "|" + raw.getNanoAmount() + "|" + raw.getSeqno();
                policyQuorumEngine.enforceQuorumOrThrow(Chain.TON, raw.getFromAddress(),
                        raw.getToAddress(), String.valueOf(raw.getNanoAmount()), intent);
            }
            if (mode == SigningCustodyMode.TSS_MPC) {
                byte[] pub32 = tssMpcEngine.getMpcPublicKeyBytes(Chain.TON, raw.getFromAddress());
                byte[] sig64 = tssMpcEngine.thresholdSignEd25519Frost(Chain.TON, raw.getFromAddress(), cellHash32);
                return buildTonSignedJson(cellHash32, sig64, pub32);
            }
            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                int m = multisigProperties.getThreshold();
                int n = multisigProperties.getTotalSigners();
                return coldKeyVault.withCosignerKeys(Chain.TON, n, cosignerKeys -> {
                    JSONArray sigs = new JSONArray();
                    ByteArrayOutputStream multiPayload = new ByteArrayOutputStream();
                    for (int i = 0; i < m; i++) {
                        Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(cosignerKeys.get(i), 0);
                        byte[] sig64 = ed25519Sign(priv, cellHash32);
                        sigs.add(Hex.toHexString(sig64));
                        multiPayload.writeBytes(sig64);
                    }
                    multiPayload.writeBytes(cellHash32);
                    JSONObject resp = new JSONObject();
                    resp.put("scheme", "TON_MULTISIG_ORDER_V2");
                    resp.put("threshold", m);
                    resp.put("boc", Base64.encode(multiPayload.toByteArray()));
                    resp.put("signatures", sigs);
                    return resp.toJSONString();
                });
            }

            String respJson = coldKeyVault.withSigningKey(Chain.TON, raw.getFromAddress(), keyBytes -> {
                Ed25519PrivateKeyParameters privKey = new Ed25519PrivateKeyParameters(padOrTrim32(keyBytes), 0);
                byte[] pub32 = privKey.generatePublicKey().getEncoded();
                byte[] sig64 = ed25519Sign(privKey, cellHash32);
                return buildTonSignedJson(cellHash32, sig64, pub32);
            });
            log.info("[COLD_SIGN_TON][{}] from={}, to={}, nanoAmount={} 离线签名完成",
                    mode, raw.getFromAddress(), raw.getToAddress(), raw.getNanoAmount());
            return respJson;
        });
    }

    // ==================== XRP Ledger (secp256k1 SHA-512Half) 离线签名 ====================

    @PostMapping("/sign/xrp")
    public CommonResult<String> signXrp(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            MultiChainSignRaws.XrpRaw raw = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.XrpRaw.class
            );
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.XRP);
            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                return onChainMultisigEngine.signXrpNativeMultisig(raw);
            }
            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                String intent = raw.getToAddress() + "|" + raw.getAmountDrops() + "|" + raw.getSequence();
                policyQuorumEngine.enforceQuorumOrThrow(Chain.XRP, raw.getFromAddress(),
                        raw.getToAddress(), String.valueOf(raw.getAmountDrops()), intent);
            }
            byte[] half32 = computeXrpSingleSignDigest(raw);
            if (mode == SigningCustodyMode.TSS_MPC) {
                Sign.SignatureData sigData = tssMpcEngine.thresholdSignSecp256k1Digest(
                        Chain.XRP, raw.getFromAddress(), half32);
                return Hex.toHexString(toRecoverable65Bytes(sigData)) + Hex.toHexString(half32);
            }

            String txBlobHex = coldKeyVault.withSigningKey(Chain.XRP, raw.getFromAddress(), keyBytes -> {
                ECKeyPair ecKeyPair = ECKeyPair.create(new BigInteger(1, keyBytes));
                Sign.SignatureData sigData = Sign.signMessage(half32, ecKeyPair, false);
                return Hex.toHexString(toRecoverable65Bytes(sigData)) + Hex.toHexString(half32);
            });
            log.info("[COLD_SIGN_XRP][{}] from={}, to={}, drops={} 离线签名完成",
                    mode, raw.getFromAddress(), raw.getToAddress(), raw.getAmountDrops());
            return txBlobHex;
        });
    }

    // ==================== Filecoin & UTXO 系 (BTC / LTC / DOGE) & Aleo 离线签名 ====================

    @PostMapping("/sign/fil")
    public CommonResult<String> signFil(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            FilSignPayload payload = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, FilSignPayload.class
            );
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.FIL);
            byte[] cidHash = Base64.decode(payload.getData());
            Blake2bDigest blake2b = new Blake2bDigest(256);
            blake2b.update(cidHash, 0, cidHash.length);
            byte[] digest = new byte[32];
            blake2b.doFinal(digest, 0);

            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                policyQuorumEngine.enforceQuorumOrThrow(Chain.FIL, payload.getFromAddress(), "FIL_ACTOR", "FIL",
                        Hex.toHexString(digest));
            }
            if (mode == SigningCustodyMode.TSS_MPC) {
                Sign.SignatureData sigData = tssMpcEngine.thresholdSignSecp256k1Digest(
                        Chain.FIL, payload.getFromAddress(), digest);
                return Base64.encode(toRecoverable65Bytes(sigData));
            }
            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                int m = multisigProperties.getThreshold();
                int n = multisigProperties.getTotalSigners();
                return coldKeyVault.withCosignerKeys(Chain.FIL, n, cosignerKeys -> {
                    ByteArrayOutputStream multiSig = new ByteArrayOutputStream(m * 65);
                    for (int i = 0; i < m; i++) {
                        ECKeyPair kp = ECKeyPair.create(new BigInteger(1, cosignerKeys.get(i)));
                        multiSig.writeBytes(toRecoverable65Bytes(Sign.signMessage(digest, kp, false)));
                    }
                    return Base64.encode(multiSig.toByteArray());
                });
            }

            String base64Sig = coldKeyVault.withSigningKey(Chain.FIL, payload.getFromAddress(), keyBytes -> {
                ECKeyPair ecKeyPair = ECKeyPair.create(new BigInteger(1, keyBytes));
                Sign.SignatureData sigData = Sign.signMessage(digest, ecKeyPair, false);
                return Base64.encode(toRecoverable65Bytes(sigData));
            });
            log.info("[COLD_SIGN_FIL][{}] from={} Filecoin 离线签名完成", mode, payload.getFromAddress());
            return base64Sig;
        });
    }

    @PostMapping("/sign/btc")
    public CommonResult<String> signBtc(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            BtcSignPayload payload = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, BtcSignPayload.class
            );
            String signerAddr = firstNonBlank(payload.getFromAddr(), payload.getFromAddress());
            SigningCustodyMode mode = multisigProperties.resolveMode(Chain.BTC);
            byte[] preimage = JSONObject.toJSONString(payload).getBytes(StandardCharsets.UTF_8);

            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                return onChainMultisigEngine.signUtxoP2shMultisig(Chain.BTC, preimage);
            }
            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                String intent = payload.getRecevieAddr() + "|" + payload.getAmount();
                policyQuorumEngine.enforceQuorumOrThrow(Chain.BTC, signerAddr,
                        payload.getRecevieAddr(), String.valueOf(payload.getAmount()), intent);
            }
            byte[] digest = DigestUtil.sha256(preimage);
            if (mode == SigningCustodyMode.TSS_MPC) {
                Sign.SignatureData sigData = tssMpcEngine.thresholdSignSecp256k1Digest(Chain.BTC, signerAddr, digest);
                return Hex.toHexString(toRecoverable65Bytes(sigData));
            }

            String signedHex = coldKeyVault.withSigningKey(Chain.BTC, signerAddr, keyBytes -> {
                ECKeyPair ecKeyPair = ECKeyPair.create(new BigInteger(1, keyBytes));
                Sign.SignatureData sigData = Sign.signMessage(digest, ecKeyPair, false);
                return Hex.toHexString(toRecoverable65Bytes(sigData));
            });
            log.info("[COLD_SIGN_BTC][{}] from={}, to={}, amount={} 离线签名完成",
                    mode, signerAddr, payload.getRecevieAddr(), payload.getAmount());
            return signedHex;
        });
    }

    @PostMapping({"/sign/ltc", "/sign/doge"})
    public CommonResult<String> signUtxo(@RequestBody RequestData<?> requestData) {
        return executeSign(() -> {
            MultiChainSignRaws.UtxoRaw payload = CoolWalletFormatParam.parseAndVerify(
                    requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.UtxoRaw.class
            );
            Chain chain = Chain.valueOf(payload.getChain().trim().toUpperCase());
            SigningCustodyMode mode = multisigProperties.resolveMode(chain);
            byte[] preimage = (payload.getUnsignedRawHex() != null && !payload.getUnsignedRawHex().isBlank())
                    ? Hex.decode(payload.getUnsignedRawHex())
                    : JSONObject.toJSONString(payload).getBytes(StandardCharsets.UTF_8);

            if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
                return onChainMultisigEngine.signUtxoP2shMultisig(chain, preimage);
            }
            if (mode == SigningCustodyMode.POLICY_QUORUM) {
                String intent = payload.getToAddress() + "|" + payload.getAmountSat();
                policyQuorumEngine.enforceQuorumOrThrow(chain, payload.getFromAddress(),
                        payload.getToAddress(), String.valueOf(payload.getAmountSat()), intent);
            }
            byte[] doubleSha256 = DigestUtil.sha256(DigestUtil.sha256(preimage));
            if (mode == SigningCustodyMode.TSS_MPC) {
                Sign.SignatureData sigData = tssMpcEngine.thresholdSignSecp256k1Digest(
                        chain, payload.getFromAddress(), doubleSha256);
                return Hex.toHexString(toRecoverable65Bytes(sigData));
            }

            String signedHex = coldKeyVault.withSigningKey(chain, payload.getFromAddress(), keyBytes -> {
                ECKeyPair ecKeyPair = ECKeyPair.create(new BigInteger(1, keyBytes));
                Sign.SignatureData sigData = Sign.signMessage(doubleSha256, ecKeyPair, false);
                return Hex.toHexString(toRecoverable65Bytes(sigData));
            });
            log.info("[COLD_SIGN_UTXO][{}] chain={}, from={}, to={}, amountSat={} 离线签名完成",
                    mode, chain, payload.getFromAddress(), payload.getToAddress(), payload.getAmountSat());
            return signedHex;
        });
    }

    @PostMapping("/sign")
    public JSONObject signAleo(@RequestBody JSONObject requestData) {
        String fromAddr = requestData.getString("from_address");
        SigningCustodyMode mode = multisigProperties.resolveMode(Chain.ALEO);
        byte[] msgBytes = requestData.toJSONString().getBytes(StandardCharsets.UTF_8);

        if (mode == SigningCustodyMode.POLICY_QUORUM) {
            try {
                policyQuorumEngine.enforceQuorumOrThrow(Chain.ALEO, fromAddr,
                        requestData.getString("to_address"), requestData.getString("amount"),
                        DigestUtil.sha256Hex(msgBytes));
            } catch (PolicyQuorumEngine.QuorumPendingException e) {
                JSONObject pending = new JSONObject();
                pending.put("code", 202);
                pending.put("status", "PENDING_QUORUM");
                pending.put("message", e.getMessage());
                pending.put("proposalId", e.getProposalId());
                return pending;
            }
        }

        String sigHex;
        if (mode == SigningCustodyMode.TSS_MPC) {
            sigHex = Hex.toHexString(tssMpcEngine.thresholdSignEd25519Frost(Chain.ALEO, fromAddr, msgBytes));
        } else if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
            int m = multisigProperties.getThreshold();
            int n = multisigProperties.getTotalSigners();
            sigHex = coldKeyVault.withCosignerKeys(Chain.ALEO, n, cosignerKeys -> {
                StringBuilder sb = new StringBuilder(m * 128);
                for (int i = 0; i < m; i++) {
                    Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(cosignerKeys.get(i), 0);
                    sb.append(Hex.toHexString(ed25519Sign(priv, msgBytes)));
                }
                return sb.toString();
            });
        } else {
            sigHex = coldKeyVault.withSigningKey(Chain.ALEO, fromAddr, keyBytes -> {
                Ed25519PrivateKeyParameters privKey = new Ed25519PrivateKeyParameters(padOrTrim32(keyBytes), 0);
                byte[] sig = ed25519Sign(privKey, msgBytes);
                return Hex.toHexString(sig);
            });
        }

        String digest = DigestUtil.sha256Hex(sigHex);
        JSONObject resp = new JSONObject();
        resp.put("id", "at1" + digest.substring(0, 58));
        resp.put("type", "execute");
        resp.put("custodyMode", mode.name());
        resp.put("signature", sigHex);
        resp.put("payload", requestData);
        log.info("[COLD_SIGN_ALEO][{}] from={}, id={} 离线签名完成", mode, fromAddr, resp.getString("id"));
        return resp;
    }

    // ==================== 内部多签路由与密码学辅助方法 ====================

    private CommonResult<String> executeSign(Supplier<String> signerAction) {
        try {
            return new CommonResult<>(0, "success", signerAction.get());
        } catch (PolicyQuorumEngine.QuorumPendingException pending) {
            return new CommonResult<>(202, pending.getMessage(), pending.getProposalId());
        }
    }

    private String signEvm(RequestData<?> requestData, Chain chain, long defaultChainId) {
        EvmRaw raw = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, EvmRaw.class
        );
        long chainId = (raw.getChainId() != null && raw.getChainId() > 0) ? raw.getChainId() : defaultChainId;
        SigningCustodyMode mode = multisigProperties.resolveMode(chain);

        if (mode == SigningCustodyMode.ONCHAIN_MULTISIG) {
            return onChainMultisigEngine.signEvmSafeExecTransaction(chain, chainId, raw);
        }

        if (mode == SigningCustodyMode.POLICY_QUORUM) {
            String target = Integer.valueOf(1).equals(raw.getType()) ? raw.getContractAddress() : raw.getToAddress();
            String amountDesc = Integer.valueOf(1).equals(raw.getType()) ? raw.getData() : String.valueOf(raw.getValue());
            String canonicalIntent = chainId + "|" + raw.getType() + "|" + target + "|" + amountDesc;
            policyQuorumEngine.enforceQuorumOrThrow(chain, raw.getFromAddress(), target, amountDesc, canonicalIntent);
        }

        RawTransaction rawTx = buildEvmRawTransaction(raw);
        if (mode == SigningCustodyMode.TSS_MPC) {
            String signedHex = tssMpcEngine.thresholdSignEvmTransaction(chain, chainId, raw.getFromAddress(), rawTx);
            log.info("[COLD_SIGN_EVM][TSS_MPC] chain={}, chainId={}, from={}, nonce={} 无重构门限签名完成",
                    chain, chainId, raw.getFromAddress(), raw.getNonce());
            return signedHex;
        }

        return coldKeyVault.withSigningKey(chain, raw.getFromAddress(), keyBytes -> {
            ECKeyPair ecKeyPair = ECKeyPair.create(new BigInteger(1, keyBytes));
            Credentials credentials = Credentials.create(ecKeyPair);
            byte[] signedBytes = chainId > 0
                    ? TransactionEncoder.signMessage(rawTx, chainId, credentials)
                    : TransactionEncoder.signMessage(rawTx, credentials);
            String signedHex = Numeric.toHexString(signedBytes);
            log.info("[COLD_SIGN_EVM][{}] chain={}, chainId={}, from={}, type={}, nonce={} 离线签名完成",
                    mode, chain, chainId, credentials.getAddress(), raw.getType(), raw.getNonce());
            return signedHex;
        });
    }

    private static RawTransaction buildEvmRawTransaction(EvmRaw raw) {
        if (Integer.valueOf(1).equals(raw.getType())) {
            return RawTransaction.createTransaction(
                    raw.getNonce(),
                    raw.getGasPrice(),
                    raw.getGasLimit(),
                    raw.getContractAddress(),
                    BigInteger.ZERO,
                    raw.getData()
            );
        }
        return RawTransaction.createEtherTransaction(
                raw.getNonce(),
                raw.getGasPrice(),
                raw.getGasLimit(),
                raw.getToAddress(),
                raw.getValue()
        );
    }

    private static String assembleTronSignedTxHex(String rawDataHex, byte[] sig65) {
        try {
            byte[] rawBytes = Hex.decode(rawDataHex);
            org.tron.trident.proto.Chain.Transaction.raw rawProto =
                    org.tron.trident.proto.Chain.Transaction.raw.parseFrom(rawBytes);
            org.tron.trident.proto.Chain.Transaction signedTx =
                    org.tron.trident.proto.Chain.Transaction.newBuilder()
                            .setRawData(rawProto)
                            .addSignature(ByteString.copyFrom(sig65))
                            .build();
            return Hex.toHexString(signedTx.toByteArray());
        } catch (Exception e) {
            throw new IllegalStateException("TRON offline signing protobuf assembly failed", e);
        }
    }

    private static String extractTronContractIntent(String rawDataHex) {
        try {
            org.tron.trident.proto.Chain.Transaction.raw rawProto =
                    org.tron.trident.proto.Chain.Transaction.raw.parseFrom(Hex.decode(rawDataHex));
            ByteArrayOutputStream contractsBuf = new ByteArrayOutputStream();
            for (org.tron.trident.proto.Chain.Transaction.Contract c : rawProto.getContractList()) {
                contractsBuf.writeBytes(c.toByteArray());
            }
            return DigestUtil.sha256Hex(contractsBuf.toByteArray());
        } catch (Exception ignored) {
            return DigestUtil.sha256Hex(rawDataHex);
        }
    }

    private static byte[] buildSolanaMessageBytes(SolRaw raw, byte[] fromPub32) {
        try {
            byte[] recentBlockhash32 = padOrTrim32(Base58.decode(raw.getRecentBlockhash()));
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            if (Integer.valueOf(1).equals(raw.getType())) {
                byte[] sourceAta = padOrTrim32(Base58.decode(raw.getSourceTokenAccount()));
                byte[] destAta = padOrTrim32(Base58.decode(raw.getDestTokenAccount()));
                byte[] mint = padOrTrim32(Base58.decode(raw.getMintAddress()));
                byte[] tokenProg = padOrTrim32(Base58.decode(SPL_TOKEN_PROGRAM_ID));

                msg.write(new byte[]{1, 0, 2});
                writeCompactU16(msg, 5);
                msg.write(fromPub32);
                msg.write(sourceAta);
                msg.write(destAta);
                msg.write(mint);
                msg.write(tokenProg);
                msg.write(recentBlockhash32);

                writeCompactU16(msg, 1);
                msg.write(4);
                writeCompactU16(msg, 4);
                msg.write(new byte[]{1, 3, 2, 0});
                ByteBuffer dataBuf = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN);
                dataBuf.put((byte) 12);
                dataBuf.putLong(raw.getAmount());
                dataBuf.put((byte) (raw.getDecimals() == null ? 6 : raw.getDecimals()));
                writeCompactU16(msg, 10);
                msg.write(dataBuf.array());
            } else {
                byte[] toPub32 = padOrTrim32(Base58.decode(raw.getToAddress()));
                byte[] systemProgram32 = new byte[32];

                msg.write(new byte[]{1, 0, 1});
                writeCompactU16(msg, 3);
                msg.write(fromPub32);
                msg.write(toPub32);
                msg.write(systemProgram32);
                msg.write(recentBlockhash32);

                writeCompactU16(msg, 1);
                msg.write(2);
                writeCompactU16(msg, 2);
                msg.write(new byte[]{0, 1});
                ByteBuffer dataBuf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
                dataBuf.putInt(2);
                dataBuf.putLong(raw.getAmount());
                writeCompactU16(msg, 12);
                msg.write(dataBuf.array());
            }
            return msg.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to build Solana message bytes", e);
        }
    }

    private static String encodeSolanaSingleSigWire(byte[] sig64, byte[] messageBytes) {
        ByteArrayOutputStream wireTx = new ByteArrayOutputStream();
        writeCompactU16(wireTx, 1);
        wireTx.writeBytes(sig64);
        wireTx.writeBytes(messageBytes);
        return Base64.encode(wireTx.toByteArray());
    }

    private String signSolanaMultiSignerWire(SolRaw raw) {
        int m = multisigProperties.getThreshold();
        int n = multisigProperties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(Chain.SOL, n, cosignerKeys -> {
            byte[] recentBlockhash32 = padOrTrim32(Base58.decode(raw.getRecentBlockhash()));
            byte[] toPub32 = padOrTrim32(Base58.decode(
                    Integer.valueOf(1).equals(raw.getType()) ? raw.getDestTokenAccount() : raw.getToAddress()));

            Ed25519PrivateKeyParameters[] signers = new Ed25519PrivateKeyParameters[m];
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            msg.writeBytes(new byte[]{(byte) m, 0, 1}); // numRequiredSignatures = m
            writeCompactU16(msg, m + 2);
            for (int i = 0; i < m; i++) {
                signers[i] = new Ed25519PrivateKeyParameters(cosignerKeys.get(i), 0);
                msg.writeBytes(signers[i].generatePublicKey().getEncoded());
            }
            msg.writeBytes(toPub32);
            msg.writeBytes(new byte[32]); // System Program
            msg.writeBytes(recentBlockhash32);

            writeCompactU16(msg, 1);
            msg.write(m + 1); // programIdIndex
            writeCompactU16(msg, 2);
            msg.writeBytes(new byte[]{0, (byte) m});
            ByteBuffer dataBuf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            dataBuf.putInt(2);
            dataBuf.putLong(raw.getAmount() == null ? 0L : raw.getAmount());
            writeCompactU16(msg, 12);
            msg.writeBytes(dataBuf.array());

            byte[] messageBytes = msg.toByteArray();
            ByteArrayOutputStream wireTx = new ByteArrayOutputStream();
            writeCompactU16(wireTx, m);
            for (int i = 0; i < m; i++) {
                wireTx.writeBytes(ed25519Sign(signers[i], messageBytes));
            }
            wireTx.writeBytes(messageBytes);
            log.info("[COLD_SIGN_SOL][ONCHAIN_MULTISIG] Solana {}-of-{} 多重签名交易封装完成", m, n);
            return Base64.encode(wireTx.toByteArray());
        });
    }

    private static byte[] computeSuiIntentDigest(String txBytesBase64) {
        byte[] txBytes = Base64.decode(txBytesBase64);
        byte[] intentMessage = new byte[3 + txBytes.length];
        System.arraycopy(txBytes, 0, intentMessage, 3, txBytes.length);
        Blake2bDigest blake2b = new Blake2bDigest(256);
        blake2b.update(intentMessage, 0, intentMessage.length);
        byte[] digest32 = new byte[32];
        blake2b.doFinal(digest32, 0);
        return digest32;
    }

    private static String encodeSuiEd25519Signature(byte[] sig64, byte[] pub32) {
        byte[] suiSerializedSig = new byte[97];
        suiSerializedSig[0] = 0x00;
        System.arraycopy(sig64, 0, suiSerializedSig, 1, 64);
        System.arraycopy(pub32, 0, suiSerializedSig, 65, 32);
        return Base64.encode(suiSerializedSig);
    }

    private static String buildAptosSingleSigJson(byte[] pub32, byte[] sig64) {
        JSONObject aptSig = new JSONObject();
        aptSig.put("type", "ed25519_signature");
        aptSig.put("public_key", "0x" + Hex.toHexString(pub32));
        aptSig.put("signature", "0x" + Hex.toHexString(sig64));
        return aptSig.toJSONString();
    }

    private static byte[] resolveTonCellHash(MultiChainSignRaws.TonRaw raw) {
        if (raw.getCellHashBase64() != null && !raw.getCellHashBase64().isBlank()) {
            return Base64.decode(raw.getCellHashBase64());
        }
        String canonical = String.join("|",
                String.valueOf(raw.getFromAddress()),
                String.valueOf(raw.getToAddress()),
                String.valueOf(raw.getNanoAmount()),
                String.valueOf(raw.getSeqno()),
                String.valueOf(raw.getValidUntil())
        );
        return DigestUtil.sha256(canonical.getBytes(StandardCharsets.UTF_8));
    }

    private static String buildTonSignedJson(byte[] cellHash32, byte[] sig64, byte[] pub32) {
        byte[] signedBocPayload = new byte[64 + cellHash32.length];
        System.arraycopy(sig64, 0, signedBocPayload, 0, 64);
        System.arraycopy(cellHash32, 0, signedBocPayload, 64, cellHash32.length);
        JSONObject resp = new JSONObject();
        resp.put("boc", Base64.encode(signedBocPayload));
        resp.put("signatureHex", Hex.toHexString(sig64));
        resp.put("publicKeyHex", Hex.toHexString(pub32));
        return resp.toJSONString();
    }

    private static byte[] computeXrpSingleSignDigest(MultiChainSignRaws.XrpRaw raw) {
        byte[] prefix = new byte[]{0x53, 0x54, 0x58, 0x00}; // 'STX\0'
        byte[] body = JSONObject.toJSONString(raw).getBytes(StandardCharsets.UTF_8);
        SHA512Digest sha512 = new SHA512Digest();
        sha512.update(prefix, 0, prefix.length);
        sha512.update(body, 0, body.length);
        byte[] full64 = new byte[64];
        sha512.doFinal(full64, 0);
        return Arrays.copyOf(full64, 32);
    }

    private static String firstNonBlank(String a, String b) {
        if (StringUtils.hasText(a)) {
            return a.trim();
        }
        return StringUtils.hasText(b) ? b.trim() : null;
    }

    private static byte[] ed25519Sign(Ed25519PrivateKeyParameters privKey, byte[] message) {
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, privKey);
        signer.update(message, 0, message.length);
        return signer.generateSignature();
    }

    private static void writeCompactU16(ByteArrayOutputStream out, int val) {
        int rem = val;
        while (true) {
            int elem = rem & 0x7F;
            rem >>>= 7;
            if (rem == 0) {
                out.write(elem);
                break;
            } else {
                out.write(elem | 0x80);
            }
        }
    }

    private static byte[] padOrTrim32(byte[] src) {
        if (src.length == 32) {
            return Arrays.copyOf(src, 32);
        }
        byte[] out = new byte[32];
        int copyLen = Math.min(src.length, 32);
        System.arraycopy(src, src.length - copyLen, out, 32 - copyLen, copyLen);
        return out;
    }

    private static byte[] toRecoverable65Bytes(Sign.SignatureData sig) {
        byte[] out = new byte[65];
        System.arraycopy(sig.getR(), 0, out, 0, 32);
        System.arraycopy(sig.getS(), 0, out, 32, 32);
        int v = sig.getV()[0] & 0xFF;
        out[64] = (byte) (v >= 27 ? (v - 27) : v);
        return out;
    }

    @Data
    public static class TronSignPayload {
        private String txID;
        private String raw_data_hex;
        private String fromAddress;
        private String address;
    }

    @Data
    public static class FilSignPayload {
        private String fromAddress;
        private String data;
    }

    @Data
    public static class BtcSignPayload {
        private String recevieAddr;
        private String fromAddr;
        private String fromAddress;
        private Long amount;
        private Long fee;
    }
}
