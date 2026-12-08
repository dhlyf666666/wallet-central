package com.dhlyf.walletservice.hook;

import com.dhlyf.walletdao.mybatis.orm.Deposit;
import com.dhlyf.walletdao.mybatis.orm.Notify;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.web.req.hook.DepositArrivalHookPayload;

/**
 * 充值到账业务钩子 SPI
 *
 * <p>当链上充值交易确认并写入 {@code deposit}、{@code account}、{@code account_transaction} 后触发。
 * 业务方可通过以下任一方式对接：
 * <ul>
 *   <li>配置 {@code wallet.hook.base-url} 或 {@code wallet.hook.deposit-arrive-url} 接收签名 Webhook；</li>
 *   <li>实现本接口并注册为 Spring Bean，接管充值入账后的业务分发（如发 MQ、写业务库、RPC 通知）。</li>
 * </ul>
 */
public interface DepositArrivalHook {

    /**
     * 构建充值到账持久化通知任务（用于事务内或紧随入账落库到 notify 表，保障至少一次投递）
     */
    Notify buildDepositNotify(Deposit deposit, Chain chain);

    /**
     * 投递一条待通知记录
     *
     * @param notify notify 表记录
     * @return 结果描述（code == 0 表示成功）
     */
    HookDeliveryResult deliver(Notify notify);

    /**
     * 本地扩展钩子：当未配置外部 HTTP URL 时，默认实现会回调此方法
     */
    default void onLocalDepositArrived(DepositArrivalHookPayload payload) {
    }

    record HookDeliveryResult(boolean success, String message) {
        public static HookDeliveryResult ok(String message) {
            return new HookDeliveryResult(true, message);
        }

        public static HookDeliveryResult fail(String message) {
            return new HookDeliveryResult(false, message);
        }
    }
}
