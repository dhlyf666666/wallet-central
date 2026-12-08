package com.dhlyf.walletservice.hook;

import cn.hutool.http.HttpResponse;
import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.TypeReference;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.common.HttpApplicationType;
import com.dhlyf.walletmodel.web.req.hook.HookEnvelope;
import com.dhlyf.walletmodel.web.req.hook.HookSignUtil;
import com.dhlyf.walletmodel.web.req.hook.WithdrawHookRequests;
import com.dhlyf.walletmodel.web.req.hook.WithdrawOrderVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.List;

/**
 * 默认提现生命周期钩子实现：支持签名 HTTP Webhook 拉取/回推与本地闭环降级模式
 */
@Slf4j
@RequiredArgsConstructor
public class DefaultWithdrawLifecycleHook implements WithdrawLifecycleHook {

    private final WalletHookProperties properties;
    private final Environment environment;

    @Override
    public List<WithdrawOrderVO> pullPendingWithdraws(Chain chain, Long lastBizId) {
        if (!properties.isEnabled()) {
            return Collections.emptyList();
        }
        String url = properties.resolveWithdrawPullUrl();
        if (!StringUtils.hasText(url)) {
            log.debug("[LOCAL_WITHDRAW_HOOK] 未配置外部 withdraw-pull-url，跳过远程拉取（可由后台或数据库直接入库提现单）");
            return Collections.emptyList();
        }

        WithdrawHookRequests.PullReq req = WithdrawHookRequests.PullReq.builder()
                .lastId(lastBizId == null ? 0L : lastBizId)
                .limit(properties.getPullBatchSize())
                .build();
        HookEnvelope<WithdrawHookRequests.PullReq> envelope = HookSignUtil.wrap(
                req, chain, "WITHDRAW_PULL", properties.getAppId(), resolveSecret()
        );

        try (HttpResponse response = HttpUtil.createPost(url)
                .header("Content-Type", HttpApplicationType.JSON.getType())
                .header("X-Wallet-App-Id", properties.getAppId())
                .timeout(properties.getTimeoutMs())
                .body(JSONObject.toJSONString(envelope))
                .execute()) {

            if (response.getStatus() != 200 || !StringUtils.hasText(response.body())) {
                log.warn("[WEBHOOK_WITHDRAW_PULL] 非预期响应 url={}, status={}", url, response.getStatus());
                return Collections.emptyList();
            }
            CommonResult<List<WithdrawOrderVO>> result = JSONObject.parseObject(
                    response.body(),
                    new TypeReference<CommonResult<List<WithdrawOrderVO>>>() {
                    }
            );
            if (result == null || (result.getCode() != 0 && result.getCode() != 200)) {
                log.warn("[WEBHOOK_WITHDRAW_PULL] 上游返回异常: {}", response.body());
                return Collections.emptyList();
            }
            return result.getData() != null ? result.getData() : Collections.emptyList();
        } catch (Exception e) {
            log.error("[WEBHOOK_WITHDRAW_PULL] 拉取上游提现单失败 url={}, err={}", url, e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public boolean onWithdrawHashed(Chain chain, WithdrawHookRequests.PushReq payload) {
        if (!properties.isEnabled()) {
            return true;
        }
        String url = properties.resolveWithdrawPushUrl();
        if (!StringUtils.hasText(url)) {
            log.info("[LOCAL_WITHDRAW_HOOK] 提现已上链本地钩子确认 chain={}, withdrawId={}, bizId={}, hash={}",
                    chain, payload.getWithdrawId(), payload.getBizId(), payload.getHash());
            return true;
        }
        HookEnvelope<WithdrawHookRequests.PushReq> envelope = HookSignUtil.wrap(
                payload, chain, "WITHDRAW_PUSH", properties.getAppId(), resolveSecret()
        );
        return postBooleanAck(url, envelope, "WEBHOOK_WITHDRAW_PUSH");
    }

    @Override
    public boolean onWithdrawCancelled(Chain chain, WithdrawHookRequests.CancelReq payload) {
        if (!properties.isEnabled()) {
            return true;
        }
        String url = properties.resolveWithdrawCancelUrl();
        if (!StringUtils.hasText(url)) {
            log.info("[LOCAL_WITHDRAW_HOOK] 提现已撤销本地钩子确认 chain={}, withdrawId={}, bizId={}",
                    chain, payload.getWithdrawId(), payload.getId());
            return true;
        }
        HookEnvelope<WithdrawHookRequests.CancelReq> envelope = HookSignUtil.wrap(
                payload, chain, "WITHDRAW_CANCEL", properties.getAppId(), resolveSecret()
        );
        return postBooleanAck(url, envelope, "WEBHOOK_WITHDRAW_CANCEL");
    }

    private boolean postBooleanAck(String url, HookEnvelope<?> envelope, String tag) {
        try (HttpResponse response = HttpUtil.createPost(url)
                .header("Content-Type", HttpApplicationType.JSON.getType())
                .header("X-Wallet-App-Id", properties.getAppId())
                .timeout(properties.getTimeoutMs())
                .body(JSONObject.toJSONString(envelope))
                .execute()) {

            String body = response.body();
            log.info("[{}] url={}, status={}, body={}", tag, url, response.getStatus(), body);
            if (response.getStatus() == 200 && StringUtils.hasText(body)) {
                JSONObject json = JSONObject.parseObject(body);
                Integer code = json != null ? json.getInteger("code") : null;
                return code != null && (code == 0 || code == 200);
            }
            return false;
        } catch (Exception e) {
            log.error("[{}] 回调失败 url={}, err={}", tag, url, e.getMessage());
            return false;
        }
    }

    private String resolveSecret() {
        if (StringUtils.hasText(properties.getSecret())) {
            return properties.getSecret();
        }
        String legacy = environment.getProperty("REQUEST_MD5_SIGN_KEY");
        return legacy != null ? legacy : "";
    }
}
