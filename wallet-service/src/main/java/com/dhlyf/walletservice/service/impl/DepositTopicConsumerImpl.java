package com.dhlyf.walletservice.service.impl;

import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.*;
import com.dhlyf.walletmodel.common.AccountTransactionType;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CoinType;
import com.dhlyf.walletservice.hook.DepositArrivalHook;
import com.dhlyf.walletservice.service.*;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.UUID;

@Service
@Slf4j
public class DepositTopicConsumerImpl implements DepositTopicConsumerService {

    @Autowired
    private DepositService depositService;
    @Autowired
    private NotifyService notifyService;
    @Autowired
    private AccountService accountService;
    @Autowired
    private ContractService contractService;
    @Autowired
    private ChainService chainService;
    @Autowired
    private DepositArrivalHook depositArrivalHook;

    //    @KafkaListener(topics = TopicImpl.DEPOSIT, groupId = "eth-group")
    public void Topic_DEPOSIT(ConsumerRecord<String, String> consumerRecord) {

        String message = consumerRecord.value();
        MDC.put("logFileName", "deposit");
        MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));

        try {
            log.info("开始保存交易数据 message:{}", message);
            JSONObject jsonObject = JSONObject.parseObject(message);
            Chain currentChain = Chain.valueOf(chainService.getChain());

            Deposit deposit = new Deposit();
            deposit.setTransactionType(jsonObject.getInteger("transactionType"));
            deposit.setSymbol(jsonObject.getString("symbol"));
            deposit.setFromAddress(jsonObject.getString("fromAddress"));
            deposit.setToAddress(jsonObject.getString("toAddress"));
            deposit.setAmount(jsonObject.getBigDecimal("amount"));
            deposit.setContract(jsonObject.getString("contract"));
            deposit.setHash(jsonObject.getString("txHash"));
            deposit.setBlockNumber(jsonObject.getLong("blockNumber"));
            deposit.setStatus(1);
            deposit.setIsCollect(0);
            deposit.setChainType(currentChain.name());

            Coin coin;
            if (Integer.valueOf(0).equals(deposit.getTransactionType())) {
                coin = contractService.getByType(CoinType.main, currentChain);
            } else {
                coin = contractService.getByAddress(deposit.getContract());
            }
            if (coin != null) {
                deposit.setCoinId(coin.getId());
            }

            log.info("准备插入数据库 deposit:{}", deposit);
            boolean saveResult = depositService.save(deposit);
            log.info("交易入库结果 result:{}", saveResult);

            if (coin != null) {
                Account account = accountService.getAccount(coin.getId(), deposit.getToAddress());
                AccountTransaction accountTransaction = new AccountTransaction();
                accountTransaction.setAccountId(account.getId());
                accountTransaction.setCoinId(coin.getId());
                accountTransaction.setCoinName(coin.getCoinName());
                accountTransaction.setType(AccountTransactionType.deposit.name());
                accountTransaction.setFromAddress(deposit.getFromAddress());
                accountTransaction.setToAddress(deposit.getToAddress());
                accountTransaction.setAmount(deposit.getAmount());
                accountTransaction.setRefId(deposit.getId());
                accountTransaction.setRealAmount(deposit.getAmount());
                accountTransaction.setFee(BigDecimal.ZERO);
                accountTransaction.setChainType(currentChain.name());
                accountService.transfer(accountTransaction);
            } else {
                log.warn("未在 coin 表中找到匹配币种配置 chain={}, contract={}, 跳过账户余额入账",
                        currentChain, deposit.getContract());
            }

            // 通过充值到账钩子构建持久化回调通知任务（替代原 finance-rpc-client）
            Notify notify = depositArrivalHook.buildDepositNotify(deposit, currentChain);
            boolean notifyResult = notifyService.save(notify);
            log.info("充值到账钩子通知入库结果 result:{}, notifyId:{}", notifyResult, notify.getId());
        } catch (Exception e) {
            log.error("处理交易数据异常", e);
            throw e;
        } finally {
            MDC.remove("logFileName");
            MDC.remove("uuid");
        }
    }
}
