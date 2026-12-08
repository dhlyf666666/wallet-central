package com.dhlyf.walletservice.hook;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * 钱包业务钩子配置项（替代原 finance-rpc-client 硬编码调用）
 *
 * <p>支持两种接入方式：
 * <ol>
 *   <li><b>Webhook HTTP 模式</b>：配置 {@code wallet.hook.base-url}（或各独立 URL），通过带 HMAC-SHA256 签名的 HTTP POST 对接外部业务/财务系统；</li>
 *   <li><b>本地闭环 / Java SPI 模式</b>：不配置外部 URL 时默认在本地闭环归档，或者在 Spring 容器中自定义 {@link DepositArrivalHook} / {@link WithdrawLifecycleHook} Bean 覆盖默认实现。</li>
 * </ol>
 */
@Data
@ConfigurationProperties(prefix = "wallet.hook")
public class WalletHookProperties {

    /** 是否启用业务钩子 */
    private boolean enabled = true;

    /** 调用方应用ID */
    private String appId = "wallet-central";

    /** HMAC-SHA256 签名密钥 */
    private String secret = "wallet-hook-default-secret";

    /** HTTP 超时时间（毫秒） */
    private int timeoutMs = 10000;

    /** 单次拉取提现单最大数量 */
    private int pullBatchSize = 50;

    /** 上游业务/财务系统基础地址，例如 http://127.0.0.1:8099/mock-finance */
    private String baseUrl = "";

    /** 充值到账回调地址（可选覆盖，默认 {baseUrl}/hook/deposit/arrive） */
    private String depositArriveUrl = "";

    /** 提现单增量拉取地址（可选覆盖，默认 {baseUrl}/hook/withdraw/pull） */
    private String withdrawPullUrl = "";

    /** 提现上链哈希回推地址（可选覆盖，默认 {baseUrl}/hook/withdraw/push） */
    private String withdrawPushUrl = "";

    /** 提现撤销回调地址（可选覆盖，默认 {baseUrl}/hook/withdraw/cancel） */
    private String withdrawCancelUrl = "";

    public String resolveDepositArriveUrl() {
        return resolveUrl(depositArriveUrl, "/hook/deposit/arrive");
    }

    public String resolveWithdrawPullUrl() {
        return resolveUrl(withdrawPullUrl, "/hook/withdraw/pull");
    }

    public String resolveWithdrawPushUrl() {
        return resolveUrl(withdrawPushUrl, "/hook/withdraw/push");
    }

    public String resolveWithdrawCancelUrl() {
        return resolveUrl(withdrawCancelUrl, "/hook/withdraw/cancel");
    }

    private String resolveUrl(String explicitUrl, String defaultPath) {
        if (StringUtils.hasText(explicitUrl)) {
            return explicitUrl.trim();
        }
        if (StringUtils.hasText(baseUrl)) {
            String trimmed = baseUrl.trim();
            if (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed + defaultPath;
        }
        return "";
    }
}
