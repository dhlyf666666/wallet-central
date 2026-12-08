package com.dhlyf.walletmodel.web.req.hook;

import com.dhlyf.walletmodel.common.Chain;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 钱包业务钩子统一通信信封（替代原 com.dhlfy.financerpcclient.RequestData）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HookEnvelope<T> {

    /** 调用方应用标识 */
    private String appId;

    /** 主链标识 */
    private Chain chain;

    /** 事件/动作类型，如 DEPOSIT_ARRIVED / WITHDRAW_PULL / WITHDRAW_PUSH / WITHDRAW_CANCEL */
    private String eventType;

    /** 毫秒时间戳 */
    private Long timestamp;

    /** 随机防重放串 */
    private String nonce;

    /** HMAC-SHA256 签名 */
    private String sign;

    /** 业务载荷 */
    private T data;
}
