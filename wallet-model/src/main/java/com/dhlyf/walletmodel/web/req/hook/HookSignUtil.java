package com.dhlyf.walletmodel.web.req.hook;

import cn.hutool.crypto.digest.HMac;
import cn.hutool.crypto.digest.HmacAlgorithm;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.dhlyf.walletmodel.common.Chain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;

/**
 * 钱包钩子签名与验签工具（采用恒定时间比较防止时序侧信道攻击，并校验时间戳防重放窗口）
 */
public final class HookSignUtil {

    /** 默认允许的最大 Webhook 时间窗口偏移（5 分钟） */
    public static final long DEFAULT_MAX_SKEW_MS = 5 * 60 * 1000L;

    private HookSignUtil() {
    }

    public static <T> HookEnvelope<T> wrap(T payload, Chain chain, String eventType, String appId, String secret) {
        long timestamp = System.currentTimeMillis();
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String safeAppId = (appId == null || appId.isBlank()) ? "wallet-central" : appId;
        String safeSecret = (secret == null) ? "" : secret;
        String sign = computeSign(safeAppId, chain, eventType, timestamp, nonce, payload, safeSecret);
        return HookEnvelope.<T>builder()
                .appId(safeAppId)
                .chain(chain)
                .eventType(eventType)
                .timestamp(timestamp)
                .nonce(nonce)
                .sign(sign)
                .data(payload)
                .build();
    }

    public static boolean verify(HookEnvelope<?> envelope, String secret) {
        return verify(envelope, secret, DEFAULT_MAX_SKEW_MS);
    }

    public static boolean verify(HookEnvelope<?> envelope, String secret, long maxSkewMs) {
        if (envelope == null || envelope.getSign() == null || envelope.getTimestamp() == null) {
            return false;
        }
        if (maxSkewMs > 0 && Math.abs(System.currentTimeMillis() - envelope.getTimestamp()) > maxSkewMs) {
            return false;
        }
        String expected = computeSign(
                envelope.getAppId(),
                envelope.getChain(),
                envelope.getEventType(),
                envelope.getTimestamp(),
                envelope.getNonce(),
                envelope.getData(),
                secret == null ? "" : secret
        );
        byte[] expectedBytes = expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        byte[] actualBytes = envelope.getSign().trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, actualBytes);
    }

    public static String computeSign(String appId, Chain chain, String eventType,
                                     Long timestamp, String nonce, Object payload, String secret) {
        String payloadJson = payload == null
                ? ""
                : JSONObject.toJSONString(payload, JSONWriter.Feature.MapSortField);
        String canonical = String.join("|",
                appId == null ? "" : appId,
                chain == null ? "" : chain.name(),
                eventType == null ? "" : eventType,
                String.valueOf(timestamp),
                nonce == null ? "" : nonce,
                payloadJson
        );
        HMac hmac = new HMac(HmacAlgorithm.HmacSHA256, secret.getBytes(StandardCharsets.UTF_8));
        return hmac.digestHex(canonical, StandardCharsets.UTF_8);
    }
}
