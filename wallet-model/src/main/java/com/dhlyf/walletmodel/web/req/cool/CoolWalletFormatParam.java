package com.dhlyf.walletmodel.web.req.cool;

import cn.hutool.crypto.asymmetric.KeyType;
import cn.hutool.crypto.asymmetric.RSA;
import cn.hutool.crypto.digest.BCrypt;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.TypeReference;
import com.dhlyf.walletmodel.base.SpringContextUtil;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.web.req.RequestData;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
public class CoolWalletFormatParam {

    /** 冷热签名报文允许的最大时间偏移窗口（5 分钟） */
    private static final long MAX_TIMESTAMP_SKEW_MS = 5 * 60 * 1000L;
    private static final int MAX_NONCE_CACHE_SIZE = 20_000;
    private static final Map<String, Long> USED_NONCES = new ConcurrentHashMap<>();

    public static RequestData formatParma(Object paramObject, Chain chain) {
        Map<String, Object> paramMap = sign(paramObject);
        String paramJson = JSONObject.toJSONString(paramMap);
        // 先用热钱包私钥执行内层 RSA 加密（认证请求源身份）
        String d = prikeyDecryptParam(paramJson);
        // 再用冷钱包公钥执行外层 RSA 加密（保护传输机密性）
        String k = publicEncryptBase64(d);
        RequestData requestData = new RequestData();
        requestData.setDataString(k);
        requestData.setData(null);
        requestData.setChain(chain);
        return requestData;
    }

    public static <T> T parseAndVerify(RequestData<?> requestData,
                                       String coolPrivateKey,
                                       String requestPublicKey,
                                       String signKey,
                                       Class<T> clazz) {
        if (requestData == null || requestData.getDataString() == null) {
            throw new IllegalArgumentException("Empty cold wallet RequestData");
        }
        RSA coolRsa = new RSA(cleanKey(coolPrivateKey), null);
        String innerEncrypted = coolRsa.decryptStr(requestData.getDataString(), KeyType.PrivateKey);

        RSA reqRsa = new RSA(null, cleanKey(requestPublicKey));
        String paramJson = reqRsa.decryptStr(innerEncrypted, KeyType.PublicKey);

        TreeMap<String, String> treeMap = JSONObject.parseObject(paramJson,
                new TypeReference<TreeMap<String, String>>() {
                });
        String providedSign = treeMap.get("sign");
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : treeMap.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (val == null || val.isEmpty() || "sign".equals(key)) {
                continue;
            }
            sb.append(key).append("=").append(val).append("&");
        }
        if (!sb.isEmpty()) {
            sb.deleteCharAt(sb.length() - 1);
        }
        String cleanSignKey = cleanKey(signKey);
        if (providedSign == null || !BCrypt.checkpw(sb.toString() + cleanSignKey, providedSign)) {
            throw new SecurityException("Cold wallet request signature verification failed");
        }

        // 防重放校验：验证时间戳有效窗口与一次性 Nonce
        verifyAntiReplay(treeMap.get("_ts"), treeMap.get("_nonce"));

        treeMap.remove("sign");
        treeMap.remove("_ts");
        treeMap.remove("_nonce");
        return JSONObject.parseObject(JSONObject.toJSONString(treeMap), clazz);
    }

    private static void verifyAntiReplay(String tsStr, String nonce) {
        long now = System.currentTimeMillis();
        if (tsStr == null || nonce == null || nonce.isBlank()) {
            throw new SecurityException("Cold wallet request missing anti-replay timestamp or nonce");
        }
        long ts;
        try {
            ts = Long.parseLong(tsStr);
        } catch (NumberFormatException e) {
            throw new SecurityException("Invalid cold wallet request timestamp");
        }
        if (Math.abs(now - ts) > MAX_TIMESTAMP_SKEW_MS) {
            throw new SecurityException("Cold wallet request expired outside 5-minute window");
        }
        if (USED_NONCES.size() > MAX_NONCE_CACHE_SIZE) {
            USED_NONCES.entrySet().removeIf(entry -> (now - entry.getValue()) > MAX_TIMESTAMP_SKEW_MS);
        }
        Long previous = USED_NONCES.putIfAbsent(nonce, now);
        if (previous != null) {
            throw new SecurityException("Cold wallet request replay attack rejected for nonce=" + nonce);
        }
    }

    private static String cleanKey(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private static String prikeyDecryptParam(String str) {
        String m = cleanKey(SpringContextUtil.getProperty("REQUEST_PRIVATE_KEY"));
        RSA rsa = new RSA(m, null);
        return rsa.encryptBase64(str, KeyType.PrivateKey);
    }

    private static String publicEncryptBase64(String str) {
        String m = cleanKey(SpringContextUtil.getProperty("COOL_PUBLIC_KEY"));
        RSA rsa = new RSA(null, m);
        return rsa.encryptBase64(str, KeyType.PublicKey);
    }

    public static Map<String, Object> sign(Object object) {
        String m = cleanKey(SpringContextUtil.getProperty("REQUEST_MD5_SIGN_KEY"));
        TreeMap<String, String> treeMap = JSONObject.parseObject(JSONObject.toJSONString(object),
                new TypeReference<TreeMap<String, String>>() {
                });
        treeMap.put("_ts", String.valueOf(System.currentTimeMillis()));
        treeMap.put("_nonce", UUID.randomUUID().toString().replace("-", ""));

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : treeMap.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (val == null || val.isEmpty() || "sign".equals(key)) {
                continue;
            }
            sb.append(key).append("=").append(val).append("&");
        }
        if (!sb.isEmpty()) {
            sb.deleteCharAt(sb.length() - 1);
        }
        String paramSign = BCrypt.hashpw(sb.toString() + m);
        Map<String, Object> rtn = new TreeMap<>(treeMap);
        rtn.put("sign", paramSign);
        return rtn;
    }
}
