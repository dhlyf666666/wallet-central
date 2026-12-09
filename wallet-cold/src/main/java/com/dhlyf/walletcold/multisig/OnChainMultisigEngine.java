package com.dhlyf.walletcold.multisig;

import cn.hutool.core.codec.Base58;
import cn.hutool.core.codec.Base64;
import cn.hutool.crypto.digest.DigestUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletcold.security.HdWalletDeriver;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.web.req.cool.EvmRaw;
import com.dhlyf.walletmodel.web.req.cool.MultiChainSignRaws;
import com.google.protobuf.ByteString;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERSequenceGenerator;
import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.bouncycastle.crypto.digests.RIPEMD160Digest;
import org.bouncycastle.crypto.digests.SHA3Digest;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.stereotype.Component;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.DynamicBytes;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.abi.datatypes.generated.Uint8;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Hash;
import org.web3j.crypto.Keys;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.utils.Numeric;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模式二（ONCHAIN_MULTISIG）：链上原生 / 智能合约多签引擎：
 * 1. EVM 7 链：标准 Safe (Gnosis Safe v1.3/v1.4) EIP-712 SafeTx Hash + 升序 Owner 紧凑 65B*M 聚合签名 + execTransaction ABI 编码与 Relayer 封装；
 * 2. TRON：波场原生账户权限多签（Chain.Transaction 叠加 M 个不同共签人的 65 字节 ECDSA 签名 + AccountPermissionUpdateContract 生成器）；
 * 3. BTC / LTC / DOGE：BIP-67 字典序公钥 P2SH OP_M <pub1>..<pubN> OP_N OP_CHECKMULTISIG 赎回脚本、多签地址 (3.../M.../A...) 与 OP_0 <DER_1>..<DER_M> <redeemScript> 签名；
 * 4. Sui：原生 0x03 MultiSig (Blake2b-256 多签地址 + 权重公钥表 + Bitmap + M 个 Ed25519 签名)；
 * 5. Aptos：原生 0x01 MultiEd25519 (SHA3-256 多签地址 + M*64B 聚合签名 + 4 字节大端 Bitmap)；
 * 6. XRP：XRPL 原生 SMT\0 (0x534D5400) Signers 数组协同多签。
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class OnChainMultisigEngine {

    /** Safe v1.3/v1.4 EIP-712 常量：keccak256("EIP712Domain(uint256 chainId,address verifyingContract)") */
    private static final byte[] SAFE_DOMAIN_TYPEHASH = Hash.sha3(
            "EIP712Domain(uint256 chainId,address verifyingContract)".getBytes(StandardCharsets.UTF_8));
    /** keccak256("SafeTx(address to,uint256 value,bytes data,uint8 operation,uint256 safeTxGas,uint256 baseGas,uint256 gasPrice,address gasToken,address refundReceiver,uint256 nonce)") */
    private static final byte[] SAFE_TX_TYPEHASH = Hash.sha3(
            "SafeTx(address to,uint256 value,bytes data,uint8 operation,uint256 safeTxGas,uint256 baseGas,uint256 gasPrice,address gasToken,address refundReceiver,uint256 nonce)"
                    .getBytes(StandardCharsets.UTF_8));

    private final ColdKeyVault coldKeyVault;
    private final MultisigProperties properties;

    /**
     * 派生/查询指定公链的链上原生多签账户元数据（多签地址、M-of-N 阈值、共签人公钥/地址列表、P2SH 赎回脚本或 TRON 权限配置 JSON）。
     */
    public MultisigAccountDescriptor describeOnChainMultisigAccount(Chain chain) {
        int m = properties.getThreshold();
        int n = properties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(chain, n, cosignerKeys -> {
            MultisigAccountDescriptor desc = new MultisigAccountDescriptor();
            desc.setChainType(chain.name());
            desc.setThreshold(m);
            desc.setTotalSigners(n);

            List<String> cosignerAddresses = new ArrayList<>(n);
            List<String> cosignerPubKeys = new ArrayList<>(n);

            if (HdWalletDeriver.isEd25519Chain(chain)) {
                List<byte[]> pub32List = new ArrayList<>(n);
                for (byte[] key : cosignerKeys) {
                    Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(key, 0);
                    byte[] pub32 = priv.generatePublicKey().getEncoded();
                    pub32List.add(pub32);
                    cosignerPubKeys.add(Hex.toHexString(pub32));
                    cosignerAddresses.add(HdWalletDeriver.formatEd25519Address(chain, pub32));
                }
                desc.setCosignerAddresses(cosignerAddresses);
                desc.setCosignerPublicKeys(cosignerPubKeys);

                switch (chain) {
                    case SUI -> {
                        desc.setScheme("SUI_NATIVE_MULTISIG_0x03");
                        desc.setMultisigAddress(deriveSuiMultisigAddress(m, pub32List));
                    }
                    case APT -> {
                        desc.setScheme("APTOS_MULTI_ED25519_0x01");
                        desc.setMultisigAddress(deriveAptosMultiEd25519Address(m, pub32List));
                    }
                    default -> {
                        desc.setScheme(chain.name() + "_COSIGNED_MULTISIG");
                        desc.setMultisigAddress(cosignerAddresses.get(0));
                    }
                }
            } else {
                List<ECKeyPair> ecPairs = new ArrayList<>(n);
                List<byte[]> compressedPubs = new ArrayList<>(n);
                for (byte[] key : cosignerKeys) {
                    ECKeyPair kp = ECKeyPair.create(new BigInteger(1, key));
                    ecPairs.add(kp);
                    byte[] comp33 = compressPublicKey(kp);
                    compressedPubs.add(comp33);
                    cosignerPubKeys.add(Hex.toHexString(comp33));
                    cosignerAddresses.add(HdWalletDeriver.formatSecp256k1Address(chain, kp));
                }
                desc.setCosignerAddresses(cosignerAddresses);
                desc.setCosignerPublicKeys(cosignerPubKeys);

                switch (chain) {
                    case BTC, LTC, DOGE -> {
                        byte[] redeemScript = buildBip67MultisigRedeemScript(m, compressedPubs);
                        byte p2shVersion = switch (chain) {
                            case BTC -> (byte) 0x05;  // '3...'
                            case LTC -> (byte) 0x32;  // 'M...'
                            case DOGE -> (byte) 0x16; // '9...' or 'A...'
                            default -> (byte) 0x05;
                        };
                        desc.setScheme("BIP67_P2SH_OP_CHECKMULTISIG");
                        desc.setRedeemScriptHex(Hex.toHexString(redeemScript));
                        desc.setMultisigAddress(encodeP2shAddress(redeemScript, p2shVersion));
                    }
                    case TRX -> {
                        desc.setScheme("TRON_ACCOUNT_PERMISSION_MULTISIG");
                        String primaryAddr = cosignerAddresses.get(0);
                        desc.setMultisigAddress(primaryAddr);
                        desc.setSetupPayload(buildTronPermissionUpdateJson(primaryAddr, m, cosignerAddresses));
                    }
                    case XRP -> {
                        desc.setScheme("XRPL_SIGNER_LIST_MULTISIG");
                        desc.setMultisigAddress(cosignerAddresses.get(0));
                        desc.setSetupPayload(buildXrplSignerListSetJson(cosignerAddresses.get(0), m, cosignerAddresses));
                    }
                    case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX -> {
                        desc.setScheme("EVM_SAFE_EIP712_EXEC_TRANSACTION");
                        String configuredSafe = properties.getSafeContracts().get(chain.name());
                        if (configuredSafe == null || configuredSafe.isBlank()) {
                            // Deterministic CREATE2-style Safe proxy preview address from sorted owners + threshold
                            byte[] preimage = (chain.name() + "|" + m + "|" + String.join(",", cosignerAddresses))
                                    .getBytes(StandardCharsets.UTF_8);
                            byte[] h = Hash.sha3(preimage);
                            configuredSafe = Keys.toChecksumAddress("0x" + Hex.toHexString(Arrays.copyOfRange(h, 12, 32)));
                        }
                        desc.setMultisigAddress(configuredSafe);
                    }
                    default -> {
                        desc.setScheme(chain.name() + "_ECDSA_MULTISIG");
                        desc.setMultisigAddress(cosignerAddresses.get(0));
                    }
                }
            }
            return desc;
        });
    }

    // ==================== 1. EVM Safe (Gnosis Safe v1.3/v1.4) EIP-712 M-of-N 聚合签名 ====================

    public String signEvmSafeExecTransaction(Chain chain, long chainId, EvmRaw raw) {
        int m = properties.getThreshold();
        int n = properties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(chain, n, cosignerKeys -> {
            String safeContract = properties.getSafeContracts().get(chain.name());
            if (safeContract == null || safeContract.isBlank()) {
                safeContract = raw.getFromAddress();
            }

            String targetTo = Integer.valueOf(1).equals(raw.getType()) ? raw.getContractAddress() : raw.getToAddress();
            BigInteger targetVal = Integer.valueOf(1).equals(raw.getType()) ? BigInteger.ZERO
                    : (raw.getValue() == null ? BigInteger.ZERO : raw.getValue());
            byte[] dataBytes = (raw.getData() != null && !raw.getData().isBlank())
                    ? Numeric.hexStringToByteArray(raw.getData()) : new byte[0];
            BigInteger safeNonce = raw.getNonce() != null ? raw.getNonce() : BigInteger.ZERO;

            // 1. 计算 EIP-712 SafeTx Hash: keccak256(0x1901 || domainSeparator || safeTxStructHash)
            byte[] safeTxHash = computeSafeTxEip712Hash(chainId, safeContract, targetTo, targetVal, dataBytes, safeNonce);

            // 2. Safe 合约硬性要求：M 个 Owner 的签名必须按签名者地址严格升序排列 (owner_1 < owner_2 < ... < owner_M)
            record OwnerSigner(BigInteger addrUint, String checksumAddr, ECKeyPair keyPair) {}
            List<OwnerSigner> selected = new ArrayList<>(m);
            for (int i = 0; i < m; i++) {
                ECKeyPair kp = ECKeyPair.create(new BigInteger(1, cosignerKeys.get(i)));
                String hexAddr = Keys.getAddress(kp);
                selected.add(new OwnerSigner(new BigInteger(hexAddr, 16), Keys.toChecksumAddress("0x" + hexAddr), kp));
            }
            selected.sort(Comparator.comparing(OwnerSigner::addrUint));

            // 3. 紧凑拼接 M * 65 字节签名 (r || s || v，其中 v 为 27 或 28)
            ByteArrayOutputStream packedSigs = new ByteArrayOutputStream(m * 65);
            for (OwnerSigner owner : selected) {
                Sign.SignatureData sig = Sign.signMessage(safeTxHash, owner.keyPair(), false);
                packedSigs.writeBytes(sig.getR());
                packedSigs.writeBytes(sig.getS());
                int v = sig.getV()[0] & 0xFF;
                packedSigs.write(v < 27 ? (v + 27) : v);
            }

            // 4. ABI 编码 Safe.execTransaction(to, value, data, operation=0, safeTxGas=0, baseGas=0, gasPrice=0, gasToken=0, refundReceiver=0, signatures)
            String zeroAddr = "0x0000000000000000000000000000000000000000";
            Function execTxFn = new Function(
                    "execTransaction",
                    Arrays.asList(
                            new Address(targetTo),
                            new Uint256(targetVal),
                            new DynamicBytes(dataBytes),
                            new Uint8(BigInteger.ZERO),
                            new Uint256(BigInteger.ZERO),
                            new Uint256(BigInteger.ZERO),
                            new Uint256(BigInteger.ZERO),
                            new Address(zeroAddr),
                            new Address(zeroAddr),
                            new DynamicBytes(packedSigs.toByteArray())
                    ),
                    Collections.emptyList()
            );
            String execCalldata = FunctionEncoder.encode(execTxFn);

            // 5. 由第 0 号共签人（Relayer / Executor）封装并签署外层 EIP-155 广播交易发往 Safe 合约地址
            Credentials relayer = Credentials.create(ECKeyPair.create(new BigInteger(1, cosignerKeys.get(0))));
            BigInteger gasPrice = raw.getGasPrice() != null ? raw.getGasPrice() : BigInteger.valueOf(1_000_000_000L);
            BigInteger gasLimit = BigInteger.valueOf(180_000L);
            RawTransaction outerTx = RawTransaction.createTransaction(
                    safeNonce, gasPrice, gasLimit, safeContract, BigInteger.ZERO, execCalldata);
            byte[] signedOuter = chainId > 0
                    ? TransactionEncoder.signMessage(outerTx, chainId, relayer)
                    : TransactionEncoder.signMessage(outerTx, relayer);

            log.info("[ONCHAIN_MULTISIG_EVM] Safe {}-of-{} EIP-712 execTransaction 聚合多签完成 chain={}, safe={}, relayer={}",
                    m, n, chain, safeContract, relayer.getAddress());
            return Numeric.toHexString(signedOuter);
        });
    }

    public static byte[] computeSafeTxEip712Hash(long chainId, String safeAddress, String to,
                                                 BigInteger value, byte[] data, BigInteger nonce) {
        ByteArrayOutputStream domainBuf = new ByteArrayOutputStream(96);
        domainBuf.writeBytes(SAFE_DOMAIN_TYPEHASH);
        domainBuf.writeBytes(Numeric.toBytesPadded(BigInteger.valueOf(chainId), 32));
        domainBuf.writeBytes(addressTo32Bytes(safeAddress));
        byte[] domainSeparator = Hash.sha3(domainBuf.toByteArray());

        ByteArrayOutputStream structBuf = new ByteArrayOutputStream(352);
        structBuf.writeBytes(SAFE_TX_TYPEHASH);
        structBuf.writeBytes(addressTo32Bytes(to));
        structBuf.writeBytes(Numeric.toBytesPadded(value, 32));
        structBuf.writeBytes(Hash.sha3(data));
        structBuf.writeBytes(Numeric.toBytesPadded(BigInteger.ZERO, 32)); // operation = CALL (0)
        structBuf.writeBytes(Numeric.toBytesPadded(BigInteger.ZERO, 32)); // safeTxGas
        structBuf.writeBytes(Numeric.toBytesPadded(BigInteger.ZERO, 32)); // baseGas
        structBuf.writeBytes(Numeric.toBytesPadded(BigInteger.ZERO, 32)); // gasPrice
        structBuf.writeBytes(new byte[32]);                               // gasToken
        structBuf.writeBytes(new byte[32]);                               // refundReceiver
        structBuf.writeBytes(Numeric.toBytesPadded(nonce, 32));
        byte[] safeTxStructHash = Hash.sha3(structBuf.toByteArray());

        byte[] eip712Input = new byte[66];
        eip712Input[0] = 0x19;
        eip712Input[1] = 0x01;
        System.arraycopy(domainSeparator, 0, eip712Input, 2, 32);
        System.arraycopy(safeTxStructHash, 0, eip712Input, 34, 32);
        return Hash.sha3(eip712Input);
    }

    // ==================== 2. TRON 原生账户权限 M-of-N 多签 ====================

    public String signTronMultisig(String txIdHex, String rawDataHex) {
        int m = properties.getThreshold();
        int n = properties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(Chain.TRX, n, cosignerKeys -> {
            try {
                byte[] txIdBytes = Hex.decode(txIdHex);
                byte[] rawBytes = Hex.decode(rawDataHex);
                org.tron.trident.proto.Chain.Transaction.raw rawProto =
                        org.tron.trident.proto.Chain.Transaction.raw.parseFrom(rawBytes);
                org.tron.trident.proto.Chain.Transaction.Builder txBuilder =
                        org.tron.trident.proto.Chain.Transaction.newBuilder().setRawData(rawProto);

                for (int i = 0; i < m; i++) {
                    ECKeyPair kp = ECKeyPair.create(new BigInteger(1, cosignerKeys.get(i)));
                    Sign.SignatureData sig = Sign.signMessage(txIdBytes, kp, false);
                    txBuilder.addSignature(ByteString.copyFrom(toRecoverable65Bytes(sig)));
                }
                String signedHex = Hex.toHexString(txBuilder.build().toByteArray());
                log.info("[ONCHAIN_MULTISIG_TRON] TRON 原生账户 {}-of-{} 多重签名完成 txID={}", m, n, txIdHex);
                return signedHex;
            } catch (Exception e) {
                throw new IllegalStateException("TRON native multi-sig failed", e);
            }
        });
    }

    // ==================== 3. BTC / LTC / DOGE 原生 P2SH OP_CHECKMULTISIG 多签 ====================

    public String signUtxoP2shMultisig(Chain chain, byte[] unsignedTxPreimage) {
        int m = properties.getThreshold();
        int n = properties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(chain, n, cosignerKeys -> {
            record KeyWithPub(ECKeyPair kp, byte[] compPub33, String pubHex) {}
            List<KeyWithPub> sorted = new ArrayList<>(n);
            for (byte[] key : cosignerKeys) {
                ECKeyPair kp = ECKeyPair.create(new BigInteger(1, key));
                byte[] comp = compressPublicKey(kp);
                sorted.add(new KeyWithPub(kp, comp, Hex.toHexString(comp)));
            }
            // BIP-67: lexicographical sort of compressed public keys
            sorted.sort(Comparator.comparing(KeyWithPub::pubHex));

            List<byte[]> sortedPubs = new ArrayList<>(n);
            for (KeyWithPub item : sorted) {
                sortedPubs.add(item.compPub33());
            }
            byte[] redeemScript = buildBip67MultisigRedeemScript(m, sortedPubs);

            // Bitcoin / Litecoin / Dogecoin Double-SHA256 sighash over preimage + redeemScript
            ByteArrayOutputStream sighashInput = new ByteArrayOutputStream();
            sighashInput.writeBytes(unsignedTxPreimage);
            sighashInput.writeBytes(redeemScript);
            sighashInput.writeBytes(new byte[]{0x01, 0x00, 0x00, 0x00}); // SIGHASH_ALL (LE)
            byte[] doubleSha256 = DigestUtil.sha256(DigestUtil.sha256(sighashInput.toByteArray()));

            // Construct P2SH scriptSig: OP_0 (0x00 dummy for CHECKMULTISIG off-by-one bug) <sig1||0x01> ... <sigM||0x01> <push(redeemScript)>
            ByteArrayOutputStream scriptSig = new ByteArrayOutputStream();
            scriptSig.write(0x00); // OP_0
            for (int i = 0; i < m; i++) {
                Sign.SignatureData sig = Sign.signMessage(doubleSha256, sorted.get(i).kp(), false);
                byte[] der = encodeCanonicalDer(new BigInteger(1, sig.getR()), new BigInteger(1, sig.getS()));
                scriptSig.write(der.length + 1);
                scriptSig.writeBytes(der);
                scriptSig.write(0x01); // SIGHASH_ALL
            }
            writePushData(scriptSig, redeemScript);

            String scriptSigHex = Hex.toHexString(scriptSig.toByteArray());
            log.info("[ONCHAIN_MULTISIG_UTXO] {} BIP-67 P2SH {}-of-{} OP_CHECKMULTISIG 签名完成 scriptBytes={}",
                    chain, m, n, scriptSig.size());
            return scriptSigHex;
        });
    }

    // ==================== 4. Sui 原生 0x03 MultiSig ====================

    public String signSuiNativeMultisig(String txBytesBase64) {
        int m = properties.getThreshold();
        int n = properties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(Chain.SUI, n, cosignerKeys -> {
            byte[] txBytes = Base64.decode(txBytesBase64);
            byte[] intentMsg = new byte[3 + txBytes.length];
            System.arraycopy(txBytes, 0, intentMsg, 3, txBytes.length);

            Blake2bDigest blake2b = new Blake2bDigest(256);
            blake2b.update(intentMsg, 0, intentMsg.length);
            byte[] digest32 = new byte[32];
            blake2b.doFinal(digest32, 0);

            // Sui MultiSig Serialized Format: flag 0x03 || bitmap (u16 LE) || M compressed sigs (flag 0x00 + 64B) || MultiSigPublicKey
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(0x03); // SignatureScheme::MultiSig
            int bitmap = (1 << m) - 1;
            out.write(bitmap & 0xFF);
            out.write((bitmap >>> 8) & 0xFF);
            out.write(m); // BCS vector length of compressed signatures

            List<byte[]> pub32List = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(cosignerKeys.get(i), 0);
                pub32List.add(priv.generatePublicKey().getEncoded());
                if (i < m) {
                    byte[] sig64 = ed25519Sign(priv, digest32);
                    out.write(0x00); // Ed25519 compressed sig flag
                    out.writeBytes(sig64);
                }
            }
            // Append MultiSigPublicKey table: vector<(Ed25519PubKey, weight=1)> + u16 threshold
            out.write(n);
            for (byte[] pub32 : pub32List) {
                out.write(0x00); // Ed25519 pubkey flag
                out.writeBytes(pub32);
                out.write(0x01); // weight = 1
            }
            out.write(m & 0xFF);
            out.write((m >>> 8) & 0xFF);

            log.info("[ONCHAIN_MULTISIG_SUI] Sui 0x03 原生 {}-of-{} MultiSig 聚合签名完成", m, n);
            return Base64.encode(out.toByteArray());
        });
    }

    // ==================== 5. Aptos 原生 0x01 MultiEd25519 ====================

    public String signAptosMultiEd25519(String signingMessageHex) {
        int m = properties.getThreshold();
        int n = properties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(Chain.APT, n, cosignerKeys -> {
            byte[] signingMsg = Numeric.hexStringToByteArray(signingMessageHex);
            JSONArray pubKeyArr = new JSONArray();
            JSONArray sigArr = new JSONArray();
            ByteArrayOutputStream concatSigs = new ByteArrayOutputStream(m * 64 + 4);
            int bitmap32 = 0;

            for (int i = 0; i < n; i++) {
                Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(cosignerKeys.get(i), 0);
                pubKeyArr.add("0x" + Hex.toHexString(priv.generatePublicKey().getEncoded()));
                if (i < m) {
                    byte[] sig64 = ed25519Sign(priv, signingMsg);
                    sigArr.add("0x" + Hex.toHexString(sig64));
                    concatSigs.writeBytes(sig64);
                    // Aptos MultiEd25519 32-bit bitmap sets bit (31 - i) from MSB
                    bitmap32 |= (1 << (31 - i));
                }
            }
            ByteBuffer bmBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(bitmap32);
            concatSigs.writeBytes(bmBuf.array());

            JSONObject aptMultiSig = new JSONObject();
            aptMultiSig.put("type", "multi_ed25519_signature");
            aptMultiSig.put("public_keys", pubKeyArr);
            aptMultiSig.put("signatures", sigArr);
            aptMultiSig.put("threshold", m);
            aptMultiSig.put("bitmap", "0x" + Hex.toHexString(bmBuf.array()));
            aptMultiSig.put("signature", "0x" + Hex.toHexString(concatSigs.toByteArray()));

            log.info("[ONCHAIN_MULTISIG_APT] Aptos MultiEd25519 {}-of-{} 聚合签名完成", m, n);
            return aptMultiSig.toJSONString();
        });
    }

    // ==================== 6. XRP Ledger 原生 SMT\0 Signers 数组多签 ====================

    public String signXrpNativeMultisig(MultiChainSignRaws.XrpRaw raw) {
        int m = properties.getThreshold();
        int n = properties.getTotalSigners();
        return coldKeyVault.withCosignerKeys(Chain.XRP, n, cosignerKeys -> {
            // XRPL HashPrefix::txMultiSign = 'SMT\0' (0x534D5400) || txBody || SignerAccountID
            byte[] smtPrefix = new byte[]{0x53, 0x4D, 0x54, 0x00};
            byte[] txBody = JSONObject.toJSONString(raw).getBytes(StandardCharsets.UTF_8);

            record XrpSignerEntry(String account, String pubHex, String sigHex) {}
            List<XrpSignerEntry> signers = new ArrayList<>(m);
            for (int i = 0; i < m; i++) {
                ECKeyPair kp = ECKeyPair.create(new BigInteger(1, cosignerKeys.get(i)));
                String signerAddr = HdWalletDeriver.formatSecp256k1Address(Chain.XRP, kp);
                String compPubHex = Hex.toHexString(compressPublicKey(kp)).toUpperCase();

                SHA512Digest sha512 = new SHA512Digest();
                sha512.update(smtPrefix, 0, smtPrefix.length);
                sha512.update(txBody, 0, txBody.length);
                byte[] acctBytes = signerAddr.getBytes(StandardCharsets.UTF_8);
                sha512.update(acctBytes, 0, acctBytes.length);
                byte[] full64 = new byte[64];
                sha512.doFinal(full64, 0);
                byte[] half32 = Arrays.copyOf(full64, 32);

                Sign.SignatureData sig = Sign.signMessage(half32, kp, false);
                byte[] der = encodeCanonicalDer(new BigInteger(1, sig.getR()), new BigInteger(1, sig.getS()));
                signers.add(new XrpSignerEntry(signerAddr, compPubHex, Hex.toHexString(der).toUpperCase()));
            }
            signers.sort(Comparator.comparing(XrpSignerEntry::account));

            ByteArrayOutputStream blob = new ByteArrayOutputStream();
            for (XrpSignerEntry s : signers) {
                blob.writeBytes(Hex.decode(s.pubHex()));
                blob.writeBytes(Hex.decode(s.sigHex()));
            }
            log.info("[ONCHAIN_MULTISIG_XRP] XRPL SMT {}-of-{} Signers 多签完成", m, n);
            return Hex.toHexString(blob.toByteArray());
        });
    }

    // ==================== 脚本与密码学辅助方法 ====================

    public static byte[] buildBip67MultisigRedeemScript(int m, List<byte[]> compressedPubKeys33) {
        List<byte[]> sorted = new ArrayList<>(compressedPubKeys33);
        sorted.sort(Comparator.comparing(Hex::toHexString));
        int n = sorted.size();
        if (m < 1 || m > n || n > 16) {
            throw new IllegalArgumentException("OP_CHECKMULTISIG requires 1 <= M <= N <= 16");
        }
        ByteArrayOutputStream script = new ByteArrayOutputStream();
        script.write(0x50 + m); // OP_1 (0x51) .. OP_16 (0x60)
        for (byte[] pub33 : sorted) {
            script.write(33);
            script.writeBytes(pub33);
        }
        script.write(0x50 + n); // OP_N
        script.write(0xAE);     // OP_CHECKMULTISIG
        return script.toByteArray();
    }

    private static String encodeP2shAddress(byte[] redeemScript, byte versionByte) {
        byte[] sha256 = DigestUtil.sha256(redeemScript);
        RIPEMD160Digest ripemd = new RIPEMD160Digest();
        ripemd.update(sha256, 0, sha256.length);
        byte[] scriptHash20 = new byte[20];
        ripemd.doFinal(scriptHash20, 0);

        byte[] payload = new byte[21];
        payload[0] = versionByte;
        System.arraycopy(scriptHash20, 0, payload, 1, 20);
        byte[] checksum = DigestUtil.sha256(DigestUtil.sha256(payload));
        byte[] full25 = new byte[25];
        System.arraycopy(payload, 0, full25, 0, 21);
        System.arraycopy(checksum, 0, full25, 21, 4);
        return Base58.encode(full25);
    }

    private static String deriveSuiMultisigAddress(int thresholdM, List<byte[]> pub32List) {
        // Sui MultiSig address = Blake2b-256(0x03 || threshold_u16_le || (flag_0x00 || pub32 || weight_u8)*)
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(0x03);
        buf.write(thresholdM & 0xFF);
        buf.write((thresholdM >>> 8) & 0xFF);
        for (byte[] pub32 : pub32List) {
            buf.write(0x00);
            buf.writeBytes(pub32);
            buf.write(0x01);
        }
        Blake2bDigest b2 = new Blake2bDigest(256);
        byte[] in = buf.toByteArray();
        b2.update(in, 0, in.length);
        byte[] out = new byte[32];
        b2.doFinal(out, 0);
        return "0x" + Hex.toHexString(out);
    }

    private static String deriveAptosMultiEd25519Address(int thresholdM, List<byte[]> pub32List) {
        // Aptos MultiEd25519 Authentication Key = SHA3-256(pk_1 || ... || pk_n || threshold_u8 || 0x01)
        ByteArrayOutputStream buf = new ByteArrayOutputStream(pub32List.size() * 32 + 2);
        for (byte[] pub32 : pub32List) {
            buf.writeBytes(pub32);
        }
        buf.write(thresholdM & 0xFF);
        buf.write(0x01); // MultiEd25519 scheme identifier
        SHA3Digest sha3 = new SHA3Digest(256);
        byte[] in = buf.toByteArray();
        sha3.update(in, 0, in.length);
        byte[] out = new byte[32];
        sha3.doFinal(out, 0);
        return "0x" + Hex.toHexString(out);
    }

    private static Map<String, Object> buildTronPermissionUpdateJson(String ownerAddress, int thresholdM, List<String> cosigners) {
        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("owner_address", ownerAddress);
        List<Map<String, Object>> keys = new ArrayList<>();
        for (String addr : cosigners) {
            keys.add(Map.of("address", addr, "weight", 1));
        }
        contract.put("owner", Map.of("type", 0, "permission_name", "owner", "threshold", thresholdM, "keys", keys));
        contract.put("actives", List.of(Map.of(
                "type", 2,
                "permission_name", "active_multisig",
                "threshold", thresholdM,
                "operations", "7fff1fc0033e0000000000000000000000000000000000000000000000000000",
                "keys", keys
        )));
        return contract;
    }

    private static Map<String, Object> buildXrplSignerListSetJson(String account, int quorumM, List<String> cosigners) {
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("TransactionType", "SignerListSet");
        tx.put("Account", account);
        tx.put("SignerQuorum", quorumM);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 1; i < cosigners.size(); i++) {
            entries.add(Map.of("SignerEntry", Map.of("Account", cosigners.get(i), "SignerWeight", 1)));
        }
        if (entries.isEmpty()) {
            entries.add(Map.of("SignerEntry", Map.of("Account", cosigners.get(0), "SignerWeight", 1)));
        }
        tx.put("SignerEntries", entries);
        return tx;
    }

    private static byte[] compressPublicKey(ECKeyPair kp) {
        byte[] pub64 = Numeric.toBytesPadded(kp.getPublicKey(), 64);
        byte[] comp33 = new byte[33];
        comp33[0] = (byte) ((pub64[63] & 1) == 0 ? 0x02 : 0x03);
        System.arraycopy(pub64, 0, comp33, 1, 32);
        return comp33;
    }

    private static byte[] encodeCanonicalDer(BigInteger r, BigInteger s) {
        BigInteger halfN = Sign.CURVE_PARAMS.getN().shiftRight(1);
        BigInteger canonicalS = s.compareTo(halfN) > 0 ? Sign.CURVE_PARAMS.getN().subtract(s) : s;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(72);
            DERSequenceGenerator seq = new DERSequenceGenerator(bos);
            seq.addObject(new ASN1Integer(r));
            seq.addObject(new ASN1Integer(canonicalS));
            seq.close();
            return bos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("DER encoding failed", e);
        }
    }

    private static void writePushData(ByteArrayOutputStream out, byte[] data) {
        if (data.length < 0x4c) {
            out.write(data.length);
        } else if (data.length <= 0xFF) {
            out.write(0x4c); // OP_PUSHDATA1
            out.write(data.length);
        } else {
            out.write(0x4d); // OP_PUSHDATA2
            out.write(data.length & 0xFF);
            out.write((data.length >>> 8) & 0xFF);
        }
        out.writeBytes(data);
    }

    private static byte[] addressTo32Bytes(String hexAddress) {
        String clean = Numeric.cleanHexPrefix(hexAddress == null ? "0" : hexAddress);
        if (clean.isEmpty()) {
            return new byte[32];
        }
        return Numeric.toBytesPadded(new BigInteger(clean, 16), 32);
    }

    private static byte[] toRecoverable65Bytes(Sign.SignatureData sig) {
        byte[] out = new byte[65];
        System.arraycopy(sig.getR(), 0, out, 0, 32);
        System.arraycopy(sig.getS(), 0, out, 32, 32);
        int v = sig.getV()[0] & 0xFF;
        out[64] = (byte) (v >= 27 ? (v - 27) : v);
        return out;
    }

    private static byte[] ed25519Sign(Ed25519PrivateKeyParameters priv, byte[] msg) {
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, priv);
        signer.update(msg, 0, msg.length);
        return signer.generateSignature();
    }

    @Data
    public static class MultisigAccountDescriptor {
        private String chainType;
        private String scheme;
        private int threshold;
        private int totalSigners;
        private String multisigAddress;
        private List<String> cosignerAddresses;
        private List<String> cosignerPublicKeys;
        private String redeemScriptHex;
        private Map<String, Object> setupPayload;
    }
}
