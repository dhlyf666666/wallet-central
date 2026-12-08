package com.dhlyf.walletservice.hook;

import cn.hutool.http.HttpResponse;
import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.TypeReference;
import com.dhlyf.walletdao.mybatis.orm.Deposit;
import com.dhlyf.walletdao.mybatis.orm.Notify;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.HttpApplicationType;
import com.dhlyf.walletmodel.web.req.hook.DepositArrivalHookPayload;
import com.dhlyf.walletmodel.web.req.hook.HookEnvelope;
import com.dhlyf.walletmodel.web.req.hook.HookSignUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

/**
 * 默认充值到账钩子实现：支持签名 HTTP Webhook 回调与本地无外部依赖闭环模式自动切换
 */
@Slf4j
@RequiredArgsConstructor
public class DefaultDepositArrivalHook implements DepositArrivalHook {

    private static final String LOCAL_HOOK_URI = "local://hook/deposit/arrive";

    private final WalletHookProperties properties;
    private final Environment environment;

    @Override
    public Notify buildDepositNotify(Deposit deposit, Chain chain) {
        DepositArrivalHookPayload payload = DepositArrivalHookPayload.builder()
                .depositId(deposit.getId())
                .chainType(chain.name())
                .symbol(deposit.getSymbol())
                .transactionType(deposit.getTransactionType())
                .fromAddress(deposit.getFromAddress())
                .address(deposit.getToAddress())
                .amount(deposit.getAmount())
                .contractAddress(deposit.getContract())
                .txid(deposit.getHash())
                .blockHeight(deposit.getBlockNumber())
                .build();

        HookEnvelope<DepositArrivalHookPayload> envelope = HookSignUtil.wrap(
                payload,
                chain,
                "DEPOSIT_ARRIVED",
                properties.getAppId(),
                resolveSecret()
        );

        String targetUrl = resolveTargetUrl(null);
        Notify notify = new Notify();
        notify.setErrorCount(0);
        notify.setStatus(0);
        notify.setUrl(StringUtils.hasText(targetUrl) ? targetUrl : LOCAL_HOOK_URI);
        notify.setParams(JSONObject.toJSONString(envelope));
        notify.setApplicationType(HttpApplicationType.JSON.getType());
        notify.setMessage("");
        notify.setChainType(chain.name());
        return notify;
    }

    @Override
    public HookDeliveryResult deliver(Notify notify) {
        if (!properties.isEnabled()) {
            return HookDeliveryResult.ok("HOOK_DISABLED_SKIP");
        }
        String targetUrl = resolveTargetUrl(notify.getUrl());
        if (!StringUtils.hasText(targetUrl) || targetUrl.startsWith("local://")) {
            try {
                HookEnvelope<DepositArrivalHookPayload> envelope = JSONObject.parseObject(
                        notify.getParams(),
                        new TypeReference<HookEnvelope<DepositArrivalHookPayload>>() {
                        }
                );
                if (envelope != null && envelope.getData() != null) {
                    onLocalDepositArrived(envelope.getData());
                }
            } catch (Exception e) {
                log.warn("[LOCAL_DEPOSIT_HOOK] 解析通知参数提示: {}", e.getMessage());
            }
            log.info("[LOCAL_DEPOSIT_HOOK] 充值到账事件已在本地钩子闭环确认 notifyId={}, params={}",
                    notify.getId(), notify.getParams());
            return HookDeliveryResult.ok("LOCAL_HOOK_ACK");
        }

        if (!isSafeWebhookTarget(targetUrl)) {
            log.error("[WEBHOOK_SECURITY] 拦截潜在 SSRF 风险回调地址: {}", targetUrl);
            return HookDeliveryResult.fail("BLOCKED_UNSAFE_WEBHOOK_URL");
        }

        try (HttpResponse response = HttpUtil.createPost(targetUrl)
                .header("Content-Type", HttpApplicationType.JSON.getType())
                .header("X-Wallet-App-Id", properties.getAppId())
                .timeout(properties.getTimeoutMs())
                .body(notify.getParams())
                .execute()) {

            int status = response.getStatus();
            String body = response.body();
            log.info("[WEBHOOK_DEPOSIT] url={}, status={}, body={}", targetUrl, status, body);
            if (status == 200 && StringUtils.hasText(body)) {
                JSONObject json = JSONObject.parseObject(body);
                Integer code = json != null ? json.getInteger("code") : null;
                if (code != null && (code == 0 || code == 200)) {
                    return HookDeliveryResult.ok(body);
                }
                return HookDeliveryResult.fail(body);
            }
            return HookDeliveryResult.fail("HTTP_" + status + (body != null ? (":" + body) : ""));
        } catch (Exception e) {
            log.error("[WEBHOOK_DEPOSIT] 请求异常 url={}, err={}", targetUrl, e.getMessage());
            return HookDeliveryResult.fail(e.getMessage());
        }
    }

    private String resolveTargetUrl(String notifyStoredUrl) {
        if (StringUtils.hasText(notifyStoredUrl)
                && (notifyStoredUrl.startsWith("http://") || notifyStoredUrl.startsWith("https://"))) {
            return notifyStoredUrl.trim();
        }
        String configured = properties.resolveDepositArriveUrl();
        if (StringUtils.hasText(configured)) {
            return configured;
        }
        String legacyFinanceUrl = environment.getProperty("finance.url");
        if (StringUtils.hasText(legacyFinanceUrl) && StringUtils.hasText(notifyStoredUrl)
                && notifyStoredUrl.startsWith("/")) {
            return trimTrailingSlash(legacyFinanceUrl) + notifyStoredUrl;
        }
        return "";
    }

    private String resolveSecret() {
        if (StringUtils.hasText(properties.getSecret())) {
            return properties.getSecret();
        }
        String legacy = environment.getProperty("REQUEST_MD5_SIGN_KEY");
        return legacy != null ? legacy : "";
    }

    private static boolean isSafeWebhookTarget(String urlStr) {
        try {
            java.net.URI uri = java.net.URI.create(urlStr);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return false;
            }
            String s = scheme.toLowerCase();
            if (!"http".equals(s) && !"https".equals(s)) {
                return false;
            }
            String h = host.toLowerCase();
            return !h.equals("169.254.169.254")
                    && !h.equals("100.100.100.200")
                    && !h.equals("metadata.google.internal")
                    && !h.startsWith("169.254.");
        } catch (Exception e) {
            return false;
        }
    }

    private static String trimTrailingSlash(String url) {
        String t = url.trim();
        return t.endsWith("/") ? t.substring(0, t.length() - 1) : t;
    }
}
