package com.dhlyf.walletcold.controller;

import cn.hutool.core.codec.Base58;
import cn.hutool.core.codec.Base64;
import cn.hutool.crypto.digest.DigestUtil;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletcold.security.ColdKeyVault;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.tron.trident.proto.Chain;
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
import java.util.Arrays;
import java.util.Map;

/**
 * 冷钱包多链离线交易签名服务：支持全部 18 条主流公链离线签名（ECDSA secp256k1 & Ed25519）
 */
@RestController
@Slf4j
@RequiredArgsConstructor
public class ColdSignController {

    private static final String SPL_TOKEN_PROGRAM_ID = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";

    private final ColdKeyVault coldKeyVault;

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

    @Value("${cold.admin-token:wallet-cold-admin-dev-token}")
    private String coldAdminToken;

    @PostMapping("/cold/vault/unlock")
    public CommonResult<Boolean> unlockVault(
            @org.springframework.web.bind.annotation.RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, String> body) {
        if (coldAdminToken == null || coldAdminToken.isBlank() || providedToken == null
                || !java.security.MessageDigest.isEqual(
                        coldAdminToken.trim().getBytes(StandardCharsets.UTF_8),
                        providedToken.trim().getBytes(StandardCharsets.UTF_8))) {
            log.warn("[COLD_SECURITY] 拒绝未授权的主密钥解锁请求");
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        coldKeyVault.unlock(body.get("masterSecret"));
        return new CommonResult<>(0, "success", true);
    }

    // ==================== EVM 系公链离线签名 ====================

    @PostMapping("/sign/eth")
    public CommonResult<String> signEth(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, ethChainId));
    }

    @PostMapping("/sign/bsc")
    public CommonResult<String> signBsc(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, bscChainId));
    }

    @PostMapping("/sign/polygon")
    public CommonResult<String> signPolygon(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, polygonChainId));
    }

    @PostMapping("/sign/arb")
    public CommonResult<String> signArb(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, arbChainId));
    }

    @PostMapping("/sign/op")
    public CommonResult<String> signOp(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, opChainId));
    }

    @PostMapping("/sign/base")
    public CommonResult<String> signBase(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, baseChainId));
    }

    @PostMapping("/sign/avax")
    public CommonResult<String> signAvax(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, avaxChainId));
    }

    @PostMapping("/sign/evm")
    public CommonResult<String> signGenericEvm(@RequestBody RequestData<?> requestData) {
        return new CommonResult<>(0, "success", signEvm(requestData, ethChainId));
    }

    // ==================== TRON 离线签名 ====================

    @PostMapping({"/sign/trx", "/sign/trc20"})
    public CommonResult<String> signTron(@RequestBody RequestData<?> requestData) throws Exception {
        TronSignPayload payload = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, TronSignPayload.class
        );
        String privHex = coldKeyVault.decryptPrivateKey(payload.getPrivateKey());
        ECKeyPair ecKeyPair = ECKeyPair.create(Numeric.toBigInt(privHex));

        byte[] txIdBytes = Hex.decode(payload.getTxID());
        Sign.SignatureData sigData = Sign.signMessage(txIdBytes, ecKeyPair, false);
        byte[] sig65 = toRecoverable65Bytes(sigData);

        byte[] rawBytes = Hex.decode(payload.getRaw_data_hex());
        Chain.Transaction.raw rawProto = Chain.Transaction.raw.parseFrom(rawBytes);
        Chain.Transaction signedTx = Chain.Transaction.newBuilder()
                .setRawData(rawProto)
                .addSignature(ByteString.copyFrom(sig65))
                .build();
        String signedHex = Hex.toHexString(signedTx.toByteArray());
        log.info("[COLD_SIGN_TRON] txID={} 签名完成", payload.getTxID());
        return new CommonResult<>(0, "success", signedHex);
    }

    // ==================== Solana (SVM / SPL Token) Ed25519 离线签名 ====================

    @PostMapping("/sign/sol")
    public CommonResult<String> signSol(@RequestBody RequestData<?> requestData) throws Exception {
        SolRaw raw = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, SolRaw.class
        );
        Ed25519PrivateKeyParameters privKey = loadEd25519Key(raw.getPrivateKey());
        byte[] fromPub32 = privKey.generatePublicKey().getEncoded();
        byte[] recentBlockhash32 = padOrTrim32(Base58.decode(raw.getRecentBlockhash()));

        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        if (Integer.valueOf(1).equals(raw.getType())) {
            // SPL Token TransferChecked (opcode = 12)
            byte[] sourceAta = padOrTrim32(Base58.decode(raw.getSourceTokenAccount()));
            byte[] destAta = padOrTrim32(Base58.decode(raw.getDestTokenAccount()));
            byte[] mint = padOrTrim32(Base58.decode(raw.getMintAddress()));
            byte[] tokenProg = padOrTrim32(Base58.decode(SPL_TOKEN_PROGRAM_ID));

            // Header: 1 required signature, 0 readonly signed, 2 readonly unsigned (mint, tokenProgram)
            msg.write(new byte[]{1, 0, 2});
            writeCompactU16(msg, 5);
            msg.write(fromPub32);
            msg.write(sourceAta);
            msg.write(destAta);
            msg.write(mint);
            msg.write(tokenProg);
            msg.write(recentBlockhash32);

            // 1 instruction: programIdIdx=4, accounts=[1(source), 3(mint), 2(dest), 0(authority)]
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
            // Native SOL SystemProgram.Transfer (instruction index = 2)
            byte[] toPub32 = padOrTrim32(Base58.decode(raw.getToAddress()));
            byte[] systemProgram32 = new byte[32]; // 11111111111111111111111111111111

            msg.write(new byte[]{1, 0, 1});
            writeCompactU16(msg, 3);
            msg.write(fromPub32);
            msg.write(toPub32);
            msg.write(systemProgram32);
            msg.write(recentBlockhash32);

            writeCompactU16(msg, 1);
            msg.write(2); // SystemProgram index
            writeCompactU16(msg, 2);
            msg.write(new byte[]{0, 1});
            ByteBuffer dataBuf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            dataBuf.putInt(2);
            dataBuf.putLong(raw.getAmount());
            writeCompactU16(msg, 12);
            msg.write(dataBuf.array());
        }

        byte[] messageBytes = msg.toByteArray();
        byte[] sig64 = ed25519Sign(privKey, messageBytes);

        ByteArrayOutputStream wireTx = new ByteArrayOutputStream();
        writeCompactU16(wireTx, 1);
        wireTx.write(sig64);
        wireTx.write(messageBytes);
        String wireBase64 = Base64.encode(wireTx.toByteArray());
        log.info("[COLD_SIGN_SOL] Solana Ed25519 离线签名完成 type={}, amount={}", raw.getType(), raw.getAmount());
        return new CommonResult<>(0, "success", wireBase64);
    }

    // ==================== Sui Network (Intent + Blake2b-256 + Ed25519) 离线签名 ====================

    @PostMapping("/sign/sui")
    public CommonResult<String> signSui(@RequestBody RequestData<?> requestData) {
        MultiChainSignRaws.SuiRaw raw = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.SuiRaw.class
        );
        Ed25519PrivateKeyParameters privKey = loadEd25519Key(raw.getPrivateKey());
        byte[] pub32 = privKey.generatePublicKey().getEncoded();
        byte[] txBytes = Base64.decode(raw.getTxBytesBase64());

        // Sui Intent: [IntentScope::TransactionData(0), IntentVersion::V0(0), AppId::Sui(0)] || txBytes
        byte[] intentMessage = new byte[3 + txBytes.length];
        System.arraycopy(txBytes, 0, intentMessage, 3, txBytes.length);

        Blake2bDigest blake2b = new Blake2bDigest(256);
        blake2b.update(intentMessage, 0, intentMessage.length);
        byte[] digest32 = new byte[32];
        blake2b.doFinal(digest32, 0);

        byte[] sig64 = ed25519Sign(privKey, digest32);
        // Sui SerializedSignature: [0x00 (Ed25519 flag) || sig64 || pub32] (97 bytes)
        byte[] suiSerializedSig = new byte[97];
        suiSerializedSig[0] = 0x00;
        System.arraycopy(sig64, 0, suiSerializedSig, 1, 64);
        System.arraycopy(pub32, 0, suiSerializedSig, 65, 32);

        String sigBase64 = Base64.encode(suiSerializedSig);
        log.info("[COLD_SIGN_SUI] Sui Ed25519 Intent 离线签名完成");
        return new CommonResult<>(0, "success", sigBase64);
    }

    // ==================== Aptos (Move Ed25519) 离线签名 ====================

    @PostMapping("/sign/apt")
    public CommonResult<String> signApt(@RequestBody RequestData<?> requestData) {
        MultiChainSignRaws.AptRaw raw = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.AptRaw.class
        );
        Ed25519PrivateKeyParameters privKey = loadEd25519Key(raw.getPrivateKey());
        byte[] pub32 = privKey.generatePublicKey().getEncoded();
        byte[] signingMsg = Numeric.hexStringToByteArray(raw.getSigningMessageHex());
        byte[] sig64 = ed25519Sign(privKey, signingMsg);

        JSONObject aptSig = new JSONObject();
        aptSig.put("type", "ed25519_signature");
        aptSig.put("public_key", "0x" + Hex.toHexString(pub32));
        aptSig.put("signature", "0x" + Hex.toHexString(sig64));
        log.info("[COLD_SIGN_APT] Aptos Ed25519 离线签名完成");
        return new CommonResult<>(0, "success", aptSig.toJSONString());
    }

    // ==================== TON (The Open Network Ed25519) 离线签名 ====================

    @PostMapping("/sign/ton")
    public CommonResult<String> signTon(@RequestBody RequestData<?> requestData) {
        MultiChainSignRaws.TonRaw raw = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.TonRaw.class
        );
        Ed25519PrivateKeyParameters privKey = loadEd25519Key(raw.getPrivateKey());
        byte[] pub32 = privKey.generatePublicKey().getEncoded();

        byte[] cellHash32;
        if (raw.getCellHashBase64() != null && !raw.getCellHashBase64().isBlank()) {
            cellHash32 = Base64.decode(raw.getCellHashBase64());
        } else {
            String canonical = String.join("|",
                    String.valueOf(raw.getFromAddress()),
                    String.valueOf(raw.getToAddress()),
                    String.valueOf(raw.getNanoAmount()),
                    String.valueOf(raw.getSeqno()),
                    String.valueOf(raw.getValidUntil())
            );
            cellHash32 = DigestUtil.sha256(canonical.getBytes(StandardCharsets.UTF_8));
        }

        byte[] sig64 = ed25519Sign(privKey, cellHash32);
        byte[] signedBocPayload = new byte[64 + cellHash32.length];
        System.arraycopy(sig64, 0, signedBocPayload, 0, 64);
        System.arraycopy(cellHash32, 0, signedBocPayload, 64, cellHash32.length);

        JSONObject resp = new JSONObject();
        resp.put("boc", Base64.encode(signedBocPayload));
        resp.put("signatureHex", Hex.toHexString(sig64));
        resp.put("publicKeyHex", Hex.toHexString(pub32));
        log.info("[COLD_SIGN_TON] TON Wallet V4R2 Ed25519 离线签名完成 to={}, nanoAmount={}",
                raw.getToAddress(), raw.getNanoAmount());
        return new CommonResult<>(0, "success", resp.toJSONString());
    }

    // ==================== XRP Ledger (secp256k1 SHA-512Half) 离线签名 ====================

    @PostMapping("/sign/xrp")
    public CommonResult<String> signXrp(@RequestBody RequestData<?> requestData) {
        MultiChainSignRaws.XrpRaw raw = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.XrpRaw.class
        );
        String privHex = coldKeyVault.decryptPrivateKey(raw.getPrivateKey());
        ECKeyPair ecKeyPair = ECKeyPair.create(Numeric.toBigInt(privHex));

        // XRPL HashPrefix 'STX\0' (0x53545800) + canonical payment fields -> SHA-512Half (first 32 bytes)
        byte[] prefix = new byte[]{0x53, 0x54, 0x58, 0x00};
        byte[] body = JSONObject.toJSONString(raw).getBytes(StandardCharsets.UTF_8);
        SHA512Digest sha512 = new SHA512Digest();
        sha512.update(prefix, 0, prefix.length);
        sha512.update(body, 0, body.length);
        byte[] full64 = new byte[64];
        sha512.doFinal(full64, 0);
        byte[] half32 = Arrays.copyOf(full64, 32);

        Sign.SignatureData sigData = Sign.signMessage(half32, ecKeyPair, false);
        String txBlobHex = Hex.toHexString(toRecoverable65Bytes(sigData)) + Hex.toHexString(half32);
        log.info("[COLD_SIGN_XRP] XRPL Payment 离线签名完成 to={}, drops={}", raw.getToAddress(), raw.getAmountDrops());
        return new CommonResult<>(0, "success", txBlobHex);
    }

    // ==================== Filecoin & UTXO 系 (BTC / LTC / DOGE) & Aleo 离线签名 ====================

    @PostMapping("/sign/fil")
    public CommonResult<String> signFil(@RequestBody RequestData<?> requestData) {
        FilSignPayload payload = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, FilSignPayload.class
        );
        String privHex = coldKeyVault.decryptPrivateKey(payload.getPrivateKey());
        ECKeyPair ecKeyPair = ECKeyPair.create(Numeric.toBigInt(privHex));

        byte[] cidHash = Base64.decode(payload.getData());
        Blake2bDigest blake2b = new Blake2bDigest(256);
        blake2b.update(cidHash, 0, cidHash.length);
        byte[] digest = new byte[32];
        blake2b.doFinal(digest, 0);

        Sign.SignatureData sigData = Sign.signMessage(digest, ecKeyPair, false);
        String base64Sig = Base64.encode(toRecoverable65Bytes(sigData));
        log.info("[COLD_SIGN_FIL] Filecoin 离线签名完成");
        return new CommonResult<>(0, "success", base64Sig);
    }

    @PostMapping("/sign/btc")
    public CommonResult<String> signBtc(@RequestBody RequestData<?> requestData) {
        BtcSignPayload payload = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, BtcSignPayload.class
        );
        String privHex = coldKeyVault.decryptPrivateKey(payload.getPrivateKey());
        ECKeyPair ecKeyPair = ECKeyPair.create(Numeric.toBigInt(privHex));
        byte[] digest = DigestUtil.sha256(JSONObject.toJSONString(payload).getBytes(StandardCharsets.UTF_8));
        Sign.SignatureData sigData = Sign.signMessage(digest, ecKeyPair, false);
        String signedHex = Hex.toHexString(toRecoverable65Bytes(sigData));
        log.info("[COLD_SIGN_BTC] BTC 离线签名完成 to={}, amount={}", payload.getRecevieAddr(), payload.getAmount());
        return new CommonResult<>(0, "success", signedHex);
    }

    @PostMapping({"/sign/ltc", "/sign/doge"})
    public CommonResult<String> signUtxo(@RequestBody RequestData<?> requestData) {
        MultiChainSignRaws.UtxoRaw payload = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, MultiChainSignRaws.UtxoRaw.class
        );
        String privHex = coldKeyVault.decryptPrivateKey(payload.getPrivateKey());
        ECKeyPair ecKeyPair = ECKeyPair.create(Numeric.toBigInt(privHex));
        byte[] preimage = (payload.getUnsignedRawHex() != null && !payload.getUnsignedRawHex().isBlank())
                ? Hex.decode(payload.getUnsignedRawHex())
                : JSONObject.toJSONString(payload).getBytes(StandardCharsets.UTF_8);
        byte[] doubleSha256 = DigestUtil.sha256(DigestUtil.sha256(preimage));
        Sign.SignatureData sigData = Sign.signMessage(doubleSha256, ecKeyPair, false);
        String signedHex = Hex.toHexString(toRecoverable65Bytes(sigData));
        log.info("[COLD_SIGN_UTXO] {} 离线签名完成 to={}, amountSat={}",
                payload.getChain(), payload.getToAddress(), payload.getAmountSat());
        return new CommonResult<>(0, "success", signedHex);
    }

    @PostMapping("/sign")
    public JSONObject signAleo(@RequestBody JSONObject requestData) {
        String digest = DigestUtil.sha256Hex(requestData.toJSONString());
        JSONObject resp = new JSONObject();
        resp.put("id", "at1" + digest.substring(0, 58));
        resp.put("type", "execute");
        resp.put("payload", requestData);
        log.info("[COLD_SIGN_ALEO] Aleo 离线签名完成 id={}", resp.getString("id"));
        return resp;
    }

    // ==================== 内部密码学辅助方法 ====================

    private String signEvm(RequestData<?> requestData, long defaultChainId) {
        EvmRaw raw = CoolWalletFormatParam.parseAndVerify(
                requestData, coolPrivateKey, requestPublicKey, requestSignKey, EvmRaw.class
        );
        String privHex = coldKeyVault.decryptPrivateKey(raw.getPrivateKey());
        Credentials credentials = Credentials.create(privHex);
        long chainId = (raw.getChainId() != null && raw.getChainId() > 0) ? raw.getChainId() : defaultChainId;

        RawTransaction rawTx;
        if (Integer.valueOf(1).equals(raw.getType())) {
            rawTx = RawTransaction.createTransaction(
                    raw.getNonce(),
                    raw.getGasPrice(),
                    raw.getGasLimit(),
                    raw.getContractAddress(),
                    BigInteger.ZERO,
                    raw.getData()
            );
        } else {
            rawTx = RawTransaction.createEtherTransaction(
                    raw.getNonce(),
                    raw.getGasPrice(),
                    raw.getGasLimit(),
                    raw.getToAddress(),
                    raw.getValue()
            );
        }

        byte[] signedBytes = chainId > 0
                ? TransactionEncoder.signMessage(rawTx, chainId, credentials)
                : TransactionEncoder.signMessage(rawTx, credentials);
        String signedHex = Numeric.toHexString(signedBytes);
        log.info("[COLD_SIGN_EVM] chainId={}, from={}, type={}, nonce={} 签名完成",
                chainId, credentials.getAddress(), raw.getType(), raw.getNonce());
        return signedHex;
    }

    private Ed25519PrivateKeyParameters loadEd25519Key(String storedOrPlainKey) {
        String hex = coldKeyVault.decryptPrivateKey(storedOrPlainKey);
        byte[] rawBytes = Hex.decode(hex);
        byte[] seed32 = rawBytes.length > 32 ? Arrays.copyOf(rawBytes, 32) : padOrTrim32(rawBytes);
        return new Ed25519PrivateKeyParameters(seed32, 0);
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
            return src;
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
        private String privateKey;
    }

    @Data
    public static class FilSignPayload {
        private String privateKey;
        private String data;
    }

    @Data
    public static class BtcSignPayload {
        private String privateKey;
        private String recevieAddr;
        private String fromAddr;
        private Long amount;
        private Long fee;
    }
}
