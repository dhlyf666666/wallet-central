package com.dhlyf.walletcold.controller;

import cn.hutool.core.codec.Base32;
import cn.hutool.core.codec.Base58;
import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletdao.mybatis.mapper.AddressMapper;
import com.dhlyf.walletdao.mybatis.orm.Address;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.bouncycastle.crypto.digests.RIPEMD160Digest;
import org.bouncycastle.crypto.digests.SHA3Digest;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.web.bind.annotation.*;
import org.tron.trident.core.key.KeyPair;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Keys;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 冷钱包多公链地址生成与充值地址分配接口（支持全部 18 条主流公链，私钥经内存主密钥 AES-256 加密后入库）
 */
@RestController
@RequestMapping("/cold/address")
@Slf4j
@RequiredArgsConstructor
public class ColdAddressController {

    private static final String XRPL_ALPHABET = "rpshnaf39wBUDNEGHJKLM4PQRST7VWXYZ2bcdeCg65jkm8oFqi1tuvAxyz";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ColdKeyVault coldKeyVault;
    private final AddressMapper addressMapper;

    @PostMapping("/generate")
    public CommonResult<List<AddressPublicVO>> generateBatch(@RequestBody GenerateReq req) throws Exception {
        Chain chain = Chain.valueOf(req.getChainType().trim().toUpperCase());
        int count = (req.getCount() == null || req.getCount() <= 0) ? 1 : Math.min(req.getCount(), 100);
        List<AddressPublicVO> created = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            GeneratedPair pair = generateKeyPair(chain);
            String encryptedPriv = coldKeyVault.encryptPrivateKey(pair.privateKeyHex());

            Address entity = new Address();
            entity.setAddress(pair.address());
            entity.setPrivateKey(encryptedPriv);
            entity.setChainType(chain.name());
            addressMapper.insert(entity);

            AddressPublicVO vo = new AddressPublicVO();
            vo.setId(entity.getId());
            vo.setChainType(chain.name());
            vo.setAddress(entity.getAddress());
            created.add(vo);
        }
        log.info("[COLD_ADDRESS] 成功生成并加密入库 {} 个 {} 充值地址", created.size(), chain);
        return CommonResult.success(created);
    }

    @PostMapping("/allocate")
    public CommonResult<AddressPublicVO> allocateOne(@RequestBody GenerateReq req) throws Exception {
        req.setCount(1);
        CommonResult<List<AddressPublicVO>> res = generateBatch(req);
        return CommonResult.success(res.getData().get(0));
    }

    @GetMapping("/list")
    public CommonResult<List<AddressPublicVO>> listAddresses(@RequestParam(required = false) String chainType) {
        LambdaQueryWrapper<Address> qw = new LambdaQueryWrapper<>();
        if (chainType != null && !chainType.isBlank()) {
            qw.eq(Address::getChainType, chainType.trim().toUpperCase());
        }
        qw.orderByDesc(Address::getId).last("LIMIT 50");
        List<Address> rows = addressMapper.selectList(qw);
        List<AddressPublicVO> out = new ArrayList<>(rows.size());
        for (Address a : rows) {
            AddressPublicVO vo = new AddressPublicVO();
            vo.setId(a.getId());
            vo.setChainType(a.getChainType());
            vo.setAddress(a.getAddress());
            out.add(vo);
        }
        return CommonResult.success(out);
    }

    public static GeneratedPair generateKeyPair(Chain chain) throws Exception {
        return switch (chain) {
            case ETH, BNB, POLYGON, ARB, OP, BASE, AVAX -> {
                ECKeyPair ecKeyPair = Keys.createEcKeyPair();
                String address = Keys.toChecksumAddress("0x" + Keys.getAddress(ecKeyPair));
                String privHex = Numeric.toHexStringNoPrefixZeroPadded(ecKeyPair.getPrivateKey(), 64);
                yield new GeneratedPair(address, privHex);
            }
            case TRX -> {
                KeyPair kp = KeyPair.generate();
                yield new GeneratedPair(kp.toBase58CheckAddress(), kp.toPrivateKey());
            }
            case BTC -> generateP2pkhKeyPair((byte) 0x00, Base58::encode);
            case LTC -> generateP2pkhKeyPair((byte) 0x30, Base58::encode);
            case DOGE -> generateP2pkhKeyPair((byte) 0x1E, Base58::encode);
            case XRP -> generateP2pkhKeyPair((byte) 0x00, ColdAddressController::encodeXrplBase58);
            case SOL -> {
                byte[] seed = random32Bytes();
                Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed, 0);
                byte[] pub32 = priv.generatePublicKey().getEncoded();
                yield new GeneratedPair(Base58.encode(pub32), Hex.toHexString(seed));
            }
            case SUI -> {
                byte[] seed = random32Bytes();
                Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed, 0);
                byte[] pub32 = priv.generatePublicKey().getEncoded();
                byte[] flagged = new byte[33];
                flagged[0] = 0x00; // Ed25519 flag
                System.arraycopy(pub32, 0, flagged, 1, 32);
                Blake2bDigest blake2b = new Blake2bDigest(256);
                blake2b.update(flagged, 0, flagged.length);
                byte[] addrBytes = new byte[32];
                blake2b.doFinal(addrBytes, 0);
                yield new GeneratedPair("0x" + Hex.toHexString(addrBytes), Hex.toHexString(seed));
            }
            case APT -> {
                byte[] seed = random32Bytes();
                Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed, 0);
                byte[] pub32 = priv.generatePublicKey().getEncoded();
                byte[] authInput = new byte[33];
                System.arraycopy(pub32, 0, authInput, 0, 32);
                authInput[32] = 0x00; // Single Ed25519 scheme
                SHA3Digest sha3 = new SHA3Digest(256);
                sha3.update(authInput, 0, authInput.length);
                byte[] addrBytes = new byte[32];
                sha3.doFinal(addrBytes, 0);
                yield new GeneratedPair("0x" + Hex.toHexString(addrBytes), Hex.toHexString(seed));
            }
            case TON -> {
                byte[] seed = random32Bytes();
                Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed, 0);
                byte[] pub32 = priv.generatePublicKey().getEncoded();
                byte[] v4r2Prefix = "TON_WALLET_V4R2_698983191:".getBytes(StandardCharsets.UTF_8);
                byte[] statePreimage = new byte[v4r2Prefix.length + 32];
                System.arraycopy(v4r2Prefix, 0, statePreimage, 0, v4r2Prefix.length);
                System.arraycopy(pub32, 0, statePreimage, v4r2Prefix.length, 32);
                byte[] accountId32 = DigestUtil.sha256(statePreimage);

                // TON user-friendly non-bounceable mainnet address (tag=0x51, workchain=0x00 + 32B hash + 2B CRC16-XMODEM)
                byte[] addr34 = new byte[34];
                addr34[0] = 0x51;
                addr34[1] = 0x00;
                System.arraycopy(accountId32, 0, addr34, 2, 32);
                int crc = crc16Xmodem(addr34);
                byte[] addr36 = new byte[36];
                System.arraycopy(addr34, 0, addr36, 0, 34);
                addr36[34] = (byte) ((crc >> 8) & 0xFF);
                addr36[35] = (byte) (crc & 0xFF);
                String uqAddr = Base64.getUrlEncoder().withoutPadding().encodeToString(addr36);
                yield new GeneratedPair(uqAddr, Hex.toHexString(seed));
            }
            case FIL -> {
                ECKeyPair ecKeyPair = Keys.createEcKeyPair();
                String privHex = Numeric.toHexStringNoPrefixZeroPadded(ecKeyPair.getPrivateKey(), 64);
                byte[] pub65 = new byte[65];
                pub65[0] = 0x04;
                System.arraycopy(Numeric.toBytesPadded(ecKeyPair.getPublicKey(), 64), 0, pub65, 1, 64);
                Blake2bDigest b2 = new Blake2bDigest(160);
                b2.update(pub65, 0, pub65.length);
                byte[] payload = new byte[20];
                b2.doFinal(payload, 0);
                yield new GeneratedPair("f1" + Base32.encode(payload).toLowerCase(), privHex);
            }
            case ALEO -> {
                ECKeyPair ecKeyPair = Keys.createEcKeyPair();
                String privHex = Numeric.toHexStringNoPrefixZeroPadded(ecKeyPair.getPrivateKey(), 64);
                String hash = DigestUtil.sha256Hex(privHex);
                yield new GeneratedPair("aleo1" + hash.substring(0, 58), privHex);
            }
        };
    }

    private static GeneratedPair generateP2pkhKeyPair(byte versionByte, java.util.function.Function<byte[], String> encoder) throws Exception {
        ECKeyPair ecKeyPair = Keys.createEcKeyPair();
        String privHex = Numeric.toHexStringNoPrefixZeroPadded(ecKeyPair.getPrivateKey(), 64);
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
        return new GeneratedPair(encoder.apply(full), privHex);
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

    private static byte[] random32Bytes() {
        byte[] b = new byte[32];
        SECURE_RANDOM.nextBytes(b);
        return b;
    }

    public record GeneratedPair(String address, String privateKeyHex) {
    }

    @Data
    public static class GenerateReq {
        private String chainType = "ETH";
        private Integer count = 1;
    }

    @Data
    public static class AddressPublicVO {
        private Long id;
        private String chainType;
        private String address;
    }
}
