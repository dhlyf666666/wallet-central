package com.dhlyf.walletservice;

import com.dhlyf.walletdao.mybatis.orm.Deposit;
import com.dhlyf.walletdao.mybatis.orm.Notify;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.web.req.hook.DepositArrivalHookPayload;
import com.dhlyf.walletmodel.web.req.hook.HookEnvelope;
import com.dhlyf.walletmodel.web.req.hook.HookSignUtil;
import com.dhlyf.walletmodel.web.req.hook.WithdrawHookRequests;
import com.dhlyf.walletservice.hook.DefaultDepositArrivalHook;
import com.dhlyf.walletservice.hook.DefaultWithdrawLifecycleHook;
import com.dhlyf.walletservice.hook.DepositArrivalHook;
import com.dhlyf.walletservice.hook.WalletHookProperties;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicReference;

class HookSpiUnitTest {

    @Test
    void testHookSignAndTamperDetection() {
        DepositArrivalHookPayload payload = DepositArrivalHookPayload.builder()
                .depositId(101L)
                .chainType("ETH")
                .symbol("ETH")
                .transactionType(0)
                .fromAddress("0x111")
                .address("0x222")
                .amount(new BigDecimal("1.5"))
                .contractAddress("0")
                .txid("0xabc")
                .blockHeight(12345L)
                .build();

        HookEnvelope<DepositArrivalHookPayload> envelope =
                HookSignUtil.wrap(payload, Chain.ETH, "DEPOSIT_ARRIVED", "wallet-central", "test-secret");

        Assertions.assertTrue(HookSignUtil.verify(envelope, "test-secret"));
        Assertions.assertFalse(HookSignUtil.verify(envelope, "wrong-secret"));

        // Tamper amount -> verification must fail
        envelope.getData().setAmount(new BigDecimal("999.0"));
        Assertions.assertFalse(HookSignUtil.verify(envelope, "test-secret"));
    }

    @Test
    void testLocalClosedLoopFallbackHooks() {
        WalletHookProperties props = new WalletHookProperties();
        props.setBaseUrl(""); // Local closed-loop mode
        MockEnvironment env = new MockEnvironment();

        AtomicReference<DepositArrivalHookPayload> captured = new AtomicReference<>();
        DefaultDepositArrivalHook depositHook = new DefaultDepositArrivalHook(props, env) {
            @Override
            public void onLocalDepositArrived(DepositArrivalHookPayload payload) {
                captured.set(payload);
            }
        };

        Deposit deposit = new Deposit();
        deposit.setId(99L);
        deposit.setSymbol("ETH");
        deposit.setTransactionType(0);
        deposit.setFromAddress("0xaaa");
        deposit.setToAddress("0xbbb");
        deposit.setAmount(new BigDecimal("2.0"));
        deposit.setContract("0");
        deposit.setHash("0xhash99");
        deposit.setBlockNumber(200L);

        Notify notify = depositHook.buildDepositNotify(deposit, Chain.ETH);
        DepositArrivalHook.HookDeliveryResult res = depositHook.deliver(notify);
        Assertions.assertTrue(res.success());
        Assertions.assertNotNull(captured.get());
        Assertions.assertEquals("0xhash99", captured.get().getTxid());

        DefaultWithdrawLifecycleHook withdrawHook = new DefaultWithdrawLifecycleHook(props, env);
        Assertions.assertTrue(withdrawHook.pullPendingWithdraws(Chain.ETH, 0L).isEmpty());
        Assertions.assertTrue(withdrawHook.onWithdrawHashed(Chain.ETH,
                WithdrawHookRequests.PushReq.builder().bizId(1L).withdrawId(2L).hash("0xtx").build()));
        Assertions.assertTrue(withdrawHook.onWithdrawCancelled(Chain.ETH,
                WithdrawHookRequests.CancelReq.builder().id(1L).withdrawId(2L).build()));
    }
}
