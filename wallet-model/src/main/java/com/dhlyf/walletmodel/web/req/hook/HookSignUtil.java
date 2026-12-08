package com.dhlyf.walletmodel.web.req.hook;

import cn.hutool.crypto.digest.HMac;
import cn.hutool.crypto.digest.HmacAlgorithm;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.dhlyf.walletmodel.common.Chain;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 钱包钩子签名与验签工具（替代原 com.dhlfy.financerpcclient.ParamUtil）
 */
public final class HookSignUtil {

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
        if (envelope == null || envelope.getSign() == null || envelope.getTimestamp() == null) {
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
        return expected.equalsIgnoreCase(envelope.getSign());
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
