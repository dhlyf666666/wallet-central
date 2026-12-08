package com.dhlyf.walletservice.hook;

import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.web.req.hook.WithdrawHookRequests;
import com.dhlyf.walletmodel.web.req.hook.WithdrawOrderVO;

import java.util.List;

/**
 * 提现拉取与状态回推钩子 SPI（替代原 com.dhlfy:finance-rpc-client 提现相关接口）
 *
 * <p>涵盖提现全生命周期的三个扩展点：
 * <ol>
 *   <li>{@link #pullPendingWithdraws(Chain, Long)}：从上游业务系统增量拉取待出金提现单；</li>
 *   <li>{@link #onWithdrawHashed(Chain, WithdrawHookRequests.PushReq)}：热钱包签名广播上链后回推 txHash；</li>
 *   <li>{@link #onWithdrawCancelled(Chain, WithdrawHookRequests.CancelReq)}：后台撤销提现后通知上游解冻/冲正。</li>
 * </ol>
 */
public interface WithdrawLifecycleHook {

    /**
     * 增量拉取上游待处理提现单
     *
     * @param chain     当前运行主链
     * @param lastBizId 本地已入库的最大 biz_id（首次为 0）
     * @return 待入库提现单列表
     */
    List<WithdrawOrderVO> pullPendingWithdraws(Chain chain, Long lastBizId);

    /**
     * 提现广播上链成功后回推交易哈希
     *
     * @param chain   主链
     * @param payload 回推参数（bizId, withdrawId, hash 等）
     * @return true 表示上游已确认接收，钱包侧将状态流转为 PUSHED(3)
     */
    boolean onWithdrawHashed(Chain chain, WithdrawHookRequests.PushReq payload);

    /**
     * 提现撤销回调上游系统
     *
     * @param chain   主链
     * @param payload 撤销参数（bizId, withdrawId 等）
     * @return true 表示上游已确认撤销，钱包侧将状态流转为 CANCEL(5)
     */
    boolean onWithdrawCancelled(Chain chain, WithdrawHookRequests.CancelReq payload);
}
