package com.dhlyf.walletcold.controller;

import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.web.req.hook.DepositArrivalHookPayload;
import com.dhlyf.walletmodel.web.req.hook.HookEnvelope;
import com.dhlyf.walletmodel.web.req.hook.HookSignUtil;
import com.dhlyf.walletmodel.web.req.hook.WithdrawHookRequests;
import com.dhlyf.walletmodel.web.req.hook.WithdrawOrderVO;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 上游业务/财务系统 Webhook 接收端示范与闭环测试桩：
 * 完整演示如何验签并处理「充值到账通知钩子」与「提现拉取/哈希回推/撤销钩子」。
 */
@RestController
@RequestMapping("/mock-finance")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "cold.sandbox.enabled", havingValue = "true", matchIfMissing = true)
@Slf4j
public class MockFinanceHookController {

    @Value("${wallet.hook.secret:wallet-hook-default-secret}")
    private String hookSecret;

    private final AtomicLong bizIdGenerator = new AtomicLong(1000L);
    private final List<DepositArrivalHookPayload> receivedDeposits = new CopyOnWriteArrayList<>();
    private final Map<Long, SimulatedWithdrawRecord> upstreamWithdraws = new ConcurrentHashMap<>();

    /**
     * 钩子 1：接收热钱包推送的「充值到账」Webhook
     */
    @PostMapping("/hook/deposit/arrive")
    public CommonResult<Boolean> onDepositArrive(@RequestBody HookEnvelope<DepositArrivalHookPayload> envelope) {
        if (!HookSignUtil.verify(envelope, hookSecret)) {
            log.warn("[MOCK_FINANCE] 充值到账钩子验签失败: {}", envelope);
            return CommonResult.failed(401, "INVALID_SIGNATURE");
        }
        DepositArrivalHookPayload data = envelope.getData();
        receivedDeposits.add(data);
        log.info("[MOCK_FINANCE] 收到并验签通过【充值到账钩子】chain={}, txid={}, to={}, amount={} {}",
                envelope.getChain(), data.getTxid(), data.getAddress(), data.getAmount(), data.getSymbol());
        return new CommonResult<>(0, "success", true);
    }

    /**
     * 钩子 2：响应热钱包的「提现单增量拉取」请求
     */
    @PostMapping("/hook/withdraw/pull")
    public CommonResult<List<WithdrawOrderVO>> onWithdrawPull(@RequestBody HookEnvelope<WithdrawHookRequests.PullReq> envelope) {
        if (!HookSignUtil.verify(envelope, hookSecret)) {
            log.warn("[MOCK_FINANCE] 提现拉取钩子验签失败");
            return CommonResult.failed(401, "INVALID_SIGNATURE");
        }
        long lastId = (envelope.getData() != null && envelope.getData().getLastId() != null)
                ? envelope.getData().getLastId() : 0L;
        int limit = (envelope.getData() != null && envelope.getData().getLimit() != null)
                ? envelope.getData().getLimit() : 50;
        String targetChain = envelope.getChain() != null ? envelope.getChain().name() : "";

        List<WithdrawOrderVO> pending = upstreamWithdraws.values().stream()
                .filter(r -> "APPROVED_PENDING_PULL".equals(r.getStatus()))
                .filter(r -> r.getOrder().getId() > lastId)
                .filter(r -> targetChain.isEmpty() || targetChain.equalsIgnoreCase(r.getOrder().getChainType()))
                .sorted(Comparator.comparingLong(r -> r.getOrder().getId()))
                .limit(limit)
                .map(SimulatedWithdrawRecord::getOrder)
                .toList();

        if (!pending.isEmpty()) {
            log.info("[MOCK_FINANCE] 向热钱包返回 {} 条待处理提现单 chain={}, lastId={}", pending.size(), targetChain, lastId);
        }
        return new CommonResult<>(0, "success", pending);
    }

    /**
     * 钩子 3：接收热钱包提现广播上链后的 txHash 回推
     */
    @PostMapping("/hook/withdraw/push")
    public CommonResult<Boolean> onWithdrawPush(@RequestBody HookEnvelope<WithdrawHookRequests.PushReq> envelope) {
        if (!HookSignUtil.verify(envelope, hookSecret)) {
            log.warn("[MOCK_FINANCE] 提现回推钩子验签失败");
            return CommonResult.failed(401, "INVALID_SIGNATURE");
        }
        WithdrawHookRequests.PushReq req = envelope.getData();
        SimulatedWithdrawRecord record = req.getBizId() != null ? upstreamWithdraws.get(req.getBizId()) : null;
        if (record != null) {
            record.setStatus("ON_CHAIN_HASHED");
            record.setTxHash(req.getHash());
        }
        log.info("[MOCK_FINANCE] 收到并验签通过【提现上链回推钩子】chain={}, bizId={}, withdrawId={}, hash={}",
                envelope.getChain(), req.getBizId(), req.getWithdrawId(), req.getHash());
        return new CommonResult<>(0, "success", true);
    }

    /**
     * 钩子 4：接收热钱包的提现撤销通知
     */
    @PostMapping("/hook/withdraw/cancel")
    public CommonResult<Boolean> onWithdrawCancel(@RequestBody HookEnvelope<WithdrawHookRequests.CancelReq> envelope) {
        if (!HookSignUtil.verify(envelope, hookSecret)) {
            log.warn("[MOCK_FINANCE] 提现撤销钩子验签失败");
            return CommonResult.failed(401, "INVALID_SIGNATURE");
        }
        WithdrawHookRequests.CancelReq req = envelope.getData();
        SimulatedWithdrawRecord record = req.getId() != null ? upstreamWithdraws.get(req.getId()) : null;
        if (record != null) {
            record.setStatus("CANCELLED");
        }
        log.info("[MOCK_FINANCE] 收到并验签通过【提现撤销钩子】chain={}, bizId={}, withdrawId={}",
                envelope.getChain(), req.getId(), req.getWithdrawId());
        return new CommonResult<>(0, "success", true);
    }

    /**
     * 模拟上游业务系统创建一笔待拉取的提现申请
     */
    @PostMapping("/orders/withdraw")
    public CommonResult<SimulatedWithdrawRecord> submitUpstreamWithdraw(@RequestBody CreateWithdrawReq req) {
        long bizId = bizIdGenerator.incrementAndGet();
        WithdrawOrderVO vo = WithdrawOrderVO.builder()
                .id(bizId)
                .chainType(req.getChainType() == null ? "ETH" : req.getChainType().toUpperCase())
                .transactionType(req.getTransactionType() == null ? 0 : req.getTransactionType())
                .address(req.getAddress())
                .realMoney(req.getAmount())
                .contractAddress(req.getContractAddress() == null ? "0" : req.getContractAddress())
                .build();
        SimulatedWithdrawRecord rec = new SimulatedWithdrawRecord();
        rec.setOrder(vo);
        rec.setStatus("APPROVED_PENDING_PULL");
        upstreamWithdraws.put(bizId, rec);
        log.info("[MOCK_FINANCE] 已创建模拟上游提现单 bizId={}, chain={}, to={}, amount={}",
                bizId, vo.getChainType(), vo.getAddress(), vo.getRealMoney());
        return new CommonResult<>(0, "success", rec);
    }

    /**
     * 查看上游模拟系统当前收到的所有充值回调与提现状态总览
     */
    @GetMapping("/overview")
    public CommonResult<Map<String, Object>> overview() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("receivedDepositCallbacks", receivedDeposits);
        data.put("upstreamWithdrawOrders", new ArrayList<>(upstreamWithdraws.values()));
        return new CommonResult<>(0, "success", data);
    }

    @Data
    public static class CreateWithdrawReq {
        private String chainType = "ETH";
        private Integer transactionType = 0;
        private String address;
        private BigDecimal amount;
        private String contractAddress = "0";
    }

    @Data
    public static class SimulatedWithdrawRecord {
        private WithdrawOrderVO order;
        private String status;
        private String txHash;
    }
}
