package com.dhlyf.walletcold.security;

import cn.hutool.core.codec.Base32;
import cn.hutool.core.codec.Base58;
import cn.hutool.crypto.digest.DigestUtil;
import com.dhlyf.walletmodel.common.Chain;
import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.bouncycastle.crypto.digests.RIPEMD160Digest;
import org.bouncycastle.crypto.digests.SHA3Digest;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.util.encoders.Hex;
import org.tron.trident.core.key.KeyPair;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Keys;
import org.web3j.crypto.Sign;
import org.web3j.utils.Numeric;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.Function;

/**
 * 标准分层确定性（HD）密钥派生引擎：
 * - secp256k1 公链遵循 BIP-32 / BIP-44 (HMAC-SHA512 "Bitcoin seed")：m/44'/{coinType}'/{account}'/0/{index}
 * - Ed25519 公链遵循 SLIP-0010 (HMAC-SHA512 "ed25519 seed") 全硬化派生：m/44'/{coinType}'/{account}'/{index}'
 * 中间链码与父私钥字节数组在每次迭代后立即在内存中清零 (Arrays.fill 0)。
 */
public final class HdWalletDeriver {

    private static final BigInteger SECP256K1_N = new BigInteger(
            "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16);
    private static final byte[] BIP32_SEED_KEY = "Bitcoin seed".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SLIP10_ED25519_SEED_KEY = "ed25519 seed".getBytes(StandardCharsets.UTF_8);
    private static final String XRPL_ALPHABET = "rpshnaf39wBUDNEGHJKLM4PQRST7VWXYZ2bcdeCg65jkm8oFqi1tuvAxyz";
    private static final int HARDENED_BIT = 0x80000000;

    private HdWalletDeriver() {
    }

    public record DerivedAddressMeta(String address, String hdPath, String keyFingerprint) {
    }

    public static boolean isEd25519Chain(Chain chain) {
        return switch (chain) {
            case SOL, SUI, APT, TON, ALEO -> true;
            default -> false;
        };
    }

    /**
     * SLIP-0044 各公链独立 CoinType，保证 18 条公链密钥空间严格密码学隔离。
     */
    public static int slip44CoinType(Chain chain) {
        return switch (chain) {
            case BTC -> 0;
            case LTC -> 2;
            case DOGE -> 3;
            case ETH -> 60;
            case XRP -> 144;
            case TRX -> 195;
            case FIL -> 461;
            case SOL -> 501;
            case TON -> 607;
            case OP -> 614;
            case APT -> 637;
            case ALEO -> 683;
            case BNB -> 714;
            case SUI -> 784;
            case POLYGON -> 966;
            case BASE -> 8453;
            case AVAX -> 9000;
            case ARB -> 9001;
        };
    }

    public static String buildHdPath(Chain chain, int account, int addressIndex) {
        int coinType = slip44CoinType(chain);
        if (isEd25519Chain(chain)) {
            return String.format("m/44'/%d'/%d'/%d'", coinType, account, addressIndex);
        }
        return String.format("m/44'/%d'/%d'/0/%d", coinType, account, addressIndex);
    }

    /**
     * 从 512-bit 主种子按路径派生公开地址与公钥指纹，派生出的临时私钥在方法返回前彻底擦除。
     */
    public static DerivedAddressMeta derivePublicMeta(byte[] masterSeed, Chain chain, String hdPath) {
        byte[] privKey32 = derivePrivateKeyBytes(masterSeed, chain, hdPath);
        try {
            return derivePublicMetaFromPrivateKey(chain, hdPath, privKey32);
        } finally {
            Arrays.fill(privKey32, (byte) 0);
        }
    }

    public static DerivedAddressMeta derivePublicMetaFromPrivateKey(Chain chain, String hdPath, byte[] privKey32) {
        if (isEd25519Chain(chain)) {
            Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(privKey32, 0);
            byte[] pub32 = priv.generatePublicKey().getEncoded();
            String fingerprint = DigestUtil.sha256Hex(pub32).substring(0, 16);
            String address = formatEd25519Address(chain, pub32);
            return new DerivedAddressMeta(address, hdPath, fingerprint);
        } else {
            BigInteger privInt = new BigInteger(1, privKey32);
            ECKeyPair ecKeyPair = ECKeyPair.create(privInt);
            byte[] pub64 = Numeric.toBytesPadded(ecKeyPair.getPublicKey(), 64);
            String fingerprint = DigestUtil.sha256Hex(pub64).substring(0, 16);
            String address = formatSecp256k1Address(chain, ecKeyPair);
            return new DerivedAddressMeta(address, hdPath, fingerprint);
        }
    }

    /**
     * 按 BIP-32 (secp256k1) 或 SLIP-0010 (Ed25519) 派生 32 字节子私钥（调用方必须在 finally 中执行 Arrays.fill 清零）。
     */
    public static byte[] derivePrivateKeyBytes(byte[] masterSeed, Chain chain, String hdPath) {
        int[] segments = parseHdPath(hdPath);
        if (isEd25519Chain(chain)) {
            return deriveSlip10Ed25519(masterSeed, segments);
        }
        return deriveBip32Secp256k1(masterSeed, segments);
    }

    private static byte[] deriveBip32Secp256k1(byte[] seed, int[] segments) {
        byte[] i = hmacSha512(BIP32_SEED_KEY, seed);
        byte[] key = Arrays.copyOfRange(i, 0, 32);
        byte[] chainCode = Arrays.copyOfRange(i, 32, 64);
        Arrays.fill(i, (byte) 0);

        for (int index : segments) {
            byte[] data;
            if ((index & HARDENED_BIT) != 0) {
                ByteBuffer buf = ByteBuffer.allocate(37);
                buf.put((byte) 0x00);
                buf.put(key);
                buf.putInt(index);
                data = buf.array();
            } else {
                BigInteger kPar = new BigInteger(1, key);
                byte[] compressedPub33 = Sign.publicPointFromPrivate(kPar).getEncoded(true);
                ByteBuffer buf = ByteBuffer.allocate(37);
                buf.put(compressedPub33);
                buf.putInt(index);
                data = buf.array();
            }

            byte[] childI = hmacSha512(chainCode, data);
            Arrays.fill(data, (byte) 0);

            byte[] il = Arrays.copyOfRange(childI, 0, 32);
            byte[] ir = Arrays.copyOfRange(childI, 32, 64);
            Arrays.fill(childI, (byte) 0);

            BigInteger parse256Il = new BigInteger(1, il);
            Arrays.fill(il, (byte) 0);
            if (parse256Il.compareTo(SECP256K1_N) >= 0) {
                throw new IllegalStateException("Invalid BIP-32 derived key >= curve order N");
            }
            BigInteger kPar = new BigInteger(1, key);
            BigInteger ki = parse256Il.add(kPar).mod(SECP256K1_N);
            if (ki.signum() == 0) {
                throw new IllegalStateException("Invalid zero BIP-32 child key");
            }

            Arrays.fill(key, (byte) 0);
            Arrays.fill(chainCode, (byte) 0);
            key = Numeric.toBytesPadded(ki, 32);
            chainCode = ir;
        }
        Arrays.fill(chainCode, (byte) 0);
        return key;
    }

    private static byte[] deriveSlip10Ed25519(byte[] seed, int[] segments) {
        byte[] i = hmacSha512(SLIP10_ED25519_SEED_KEY, seed);
        byte[] key = Arrays.copyOfRange(i, 0, 32);
        byte[] chainCode = Arrays.copyOfRange(i, 32, 64);
        Arrays.fill(i, (byte) 0);

        for (int rawIndex : segments) {
            int hardenedIndex = rawIndex | HARDENED_BIT;
            ByteBuffer buf = ByteBuffer.allocate(37);
            buf.put((byte) 0x00);
            buf.put(key);
            buf.putInt(hardenedIndex);
            byte[] data = buf.array();

            byte[] childI = hmacSha512(chainCode, data);
            Arrays.fill(data, (byte) 0);
            Arrays.fill(key, (byte) 0);
            Arrays.fill(chainCode, (byte) 0);

            key = Arrays.copyOfRange(childI, 0, 32);
            chainCode = Arrays.copyOfRange(childI, 32, 64);
            Arrays.fill(childI, (byte) 0);
        }
        Arrays.fill(chainCode, (byte) 0);
        return key;
    }

    private static int[] parseHdPath(String hdPath) {
        if (hdPath == null || !hdPath.startsWith("m/")) {
            throw new IllegalArgumentException("Invalid HD derivation path: " + hdPath);
        }
        String[] parts = hdPath.substring(2).split("/");
        int[] indices = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            boolean hardened = p.endsWith("'") || p.endsWith("h") || p.endsWith("H");
            String digits = hardened ? p.substring(0, p.length() - 1) : p;
            int val = Integer.parseInt(digits);
            if (val < 0) {
                throw new IllegalArgumentException("Negative HD index in path: " + hdPath);
            }
            indices[i] = hardened ? (val | HARDENED_BIT) : val;
        }
        return indices;
    }

    private static byte[] hmacSha512(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(key, "HmacSHA512"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA512 computation failed", e);
        }
    }

    public static String formatSecp256k1Address(Chain chain, ECKeyPair ecKeyPair) {
        return switch (chain) {
            case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX -> Keys.toChecksumAddress("0x" + Keys.getAddress(ecKeyPair));
            case TRX -> {
                String privHex = Numeric.toHexStringNoPrefixZeroPadded(ecKeyPair.getPrivateKey(), 64);
                yield new KeyPair(privHex).toBase58CheckAddress();
            }
            case BTC -> formatP2pkhAddress(ecKeyPair, (byte) 0x00, Base58::encode);
            case LTC -> formatP2pkhAddress(ecKeyPair, (byte) 0x30, Base58::encode);
            case DOGE -> formatP2pkhAddress(ecKeyPair, (byte) 0x1E, Base58::encode);
            case XRP -> formatP2pkhAddress(ecKeyPair, (byte) 0x00, HdWalletDeriver::encodeXrplBase58);
            case FIL -> {
                byte[] pub65 = new byte[65];
                pub65[0] = 0x04;
                System.arraycopy(Numeric.toBytesPadded(ecKeyPair.getPublicKey(), 64), 0, pub65, 1, 64);
                Blake2bDigest b2 = new Blake2bDigest(160);
                b2.update(pub65, 0, pub65.length);
                byte[] payload = new byte[20];
                b2.doFinal(payload, 0);
                yield "f1" + Base32.encode(payload).toLowerCase();
            }
            default -> throw new IllegalArgumentException("Unsupported secp256k1 chain: " + chain);
        };
    }

    public static String formatEd25519Address(Chain chain, byte[] pub32) {
        return switch (chain) {
            case SOL -> Base58.encode(pub32);
            case SUI -> {
                byte[] flagged = new byte[33];
                flagged[0] = 0x00;
                System.arraycopy(pub32, 0, flagged, 1, 32);
                Blake2bDigest blake2b = new Blake2bDigest(256);
                blake2b.update(flagged, 0, flagged.length);
                byte[] addrBytes = new byte[32];
                blake2b.doFinal(addrBytes, 0);
                yield "0x" + Hex.toHexString(addrBytes);
            }
            case APT -> {
                byte[] authInput = new byte[33];
                System.arraycopy(pub32, 0, authInput, 0, 32);
                authInput[32] = 0x00;
                SHA3Digest sha3 = new SHA3Digest(256);
                sha3.update(authInput, 0, authInput.length);
                byte[] addrBytes = new byte[32];
                sha3.doFinal(addrBytes, 0);
                yield "0x" + Hex.toHexString(addrBytes);
            }
            case TON -> {
                byte[] v4r2Prefix = "TON_WALLET_V4R2_698983191:".getBytes(StandardCharsets.UTF_8);
                byte[] statePreimage = new byte[v4r2Prefix.length + 32];
                System.arraycopy(v4r2Prefix, 0, statePreimage, 0, v4r2Prefix.length);
                System.arraycopy(pub32, 0, statePreimage, v4r2Prefix.length, 32);
                byte[] accountId32 = DigestUtil.sha256(statePreimage);

                byte[] addr34 = new byte[34];
                addr34[0] = 0x51;
                addr34[1] = 0x00;
                System.arraycopy(accountId32, 0, addr34, 2, 32);
                int crc = crc16Xmodem(addr34);
                byte[] addr36 = new byte[36];
                System.arraycopy(addr34, 0, addr36, 0, 34);
                addr36[34] = (byte) ((crc >> 8) & 0xFF);
                addr36[35] = (byte) (crc & 0xFF);
                yield Base64.getUrlEncoder().withoutPadding().encodeToString(addr36);
            }
            case ALEO -> "aleo1" + DigestUtil.sha256Hex(pub32).substring(0, 58);
            default -> throw new IllegalArgumentException("Unsupported Ed25519 chain: " + chain);
        };
    }

    private static String formatP2pkhAddress(ECKeyPair ecKeyPair, byte versionByte, Function<byte[], String> encoder) {
        byte[] pubUncompressed = Numeric.toBytesPadded(ecKeyPair.getPublicKey(), 64);
        byte[] compressed = new byte[33];
        compressed[0] = (byte) ((pubUncompressed[63] & 1) == 0 ? 0x02 : 0x03);
        System.arraycopy(pubUncompressed, 0, compressed, 1, 32);

        byte[] sha256 = DigestUtil.sha256(compressed);
        RIPEMD160Digest ripemd = new RIPEMD160Digest();
        ripemd.update(sha256, 0, sha256.length);
        byte[] hash160 = new byte[20];
        ripemd.doFinal(hash160, 0);

        byte[] payload = new byte[21];
        payload[0] = versionByte;
        System.arraycopy(hash160, 0, payload, 1, 20);
        byte[] checksum = DigestUtil.sha256(DigestUtil.sha256(payload));
        byte[] full = new byte[25];
        System.arraycopy(payload, 0, full, 0, 21);
        System.arraycopy(checksum, 0, full, 21, 4);
        return encoder.apply(full);
    }

    private static String encodeXrplBase58(byte[] input) {
        BigInteger num = new BigInteger(1, input);
        StringBuilder sb = new StringBuilder();
        BigInteger base = BigInteger.valueOf(58);
        while (num.compareTo(BigInteger.ZERO) > 0) {
            BigInteger[] divRem = num.divideAndRemainder(base);
            num = divRem[0];
            sb.append(XRPL_ALPHABET.charAt(divRem[1].intValue()));
        }
        for (byte b : input) {
            if (b == 0) {
                sb.append(XRPL_ALPHABET.charAt(0));
            } else {
                break;
            }
        }
        return sb.reverse().toString();
    }

    private static int crc16Xmodem(byte[] data) {
        int crc = 0x0000;
        for (byte b : data) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return crc;
    }
}
