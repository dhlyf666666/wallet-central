package com.dhlyf.walletservice.service.impl;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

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
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Override
    public void Topic_DEPOSIT(ConsumerRecord<String, String> consumerRecord) {
        String message = consumerRecord.value();
        MDC.put("logFileName", "deposit");
        MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));

        try {
            log.info("开始处理充值入账消息 message:{}", message);
            JSONObject jsonObject = JSONObject.parseObject(message);
            Chain currentChain = Chain.valueOf(chainService.getChain());

            String txHash = jsonObject.getString("txHash");
            String toAddress = jsonObject.getString("toAddress");
            BigDecimal amount = jsonObject.getBigDecimal("amount");
            String contract = StringUtils.hasText(jsonObject.getString("contract"))
                    ? jsonObject.getString("contract") : "0";

            if (!StringUtils.hasText(txHash) || !StringUtils.hasText(toAddress)
                    || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
                log.warn("忽略非法或零金额充值报文: {}", message);
                return;
            }

            // 幂等防重检查（支持同一 txHash 内包含多个不同用户充值输出的批量交易）
            LambdaQueryWrapper<Deposit> dupCheck = new LambdaQueryWrapper<>();
            dupCheck.eq(Deposit::getChainType, currentChain.name())
                    .eq(Deposit::getHash, txHash)
                    .eq(Deposit::getToAddress, toAddress)
                    .eq(Deposit::getContract, contract);
            if (depositService.count(dupCheck) > 0) {
                log.info("充值交易已入账，幂等跳过 chain={}, hash={}, to={}", currentChain, txHash, toAddress);
                return;
            }

            // 在单一数据库事务中原子完成：deposit 入库 + account 分户行锁加款 + notify 通知落库
            transactionTemplate.executeWithoutResult(status -> {
                Deposit deposit = new Deposit();
                deposit.setTransactionType(jsonObject.getInteger("transactionType"));
                deposit.setSymbol(jsonObject.getString("symbol"));
                deposit.setFromAddress(StringUtils.hasText(jsonObject.getString("fromAddress"))
                        ? jsonObject.getString("fromAddress") : "");
                deposit.setToAddress(toAddress);
                deposit.setAmount(amount);
                deposit.setContract(contract);
                deposit.setHash(txHash);
                deposit.setBlockNumber(jsonObject.getLongValue("blockNumber"));
                deposit.setStatus(1);
                deposit.setIsCollect(0);
                deposit.setChainType(currentChain.name());

                Coin coin = Integer.valueOf(0).equals(deposit.getTransactionType())
                        ? contractService.getByType(CoinType.main, currentChain)
                        : contractService.getByAddress(contract);
                if (coin != null) {
                    deposit.setCoinId(coin.getId());
                }

                depositService.save(deposit);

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
                    log.warn("未在 coin 表中找到匹配币种配置 chain={}, contract={}, 跳过分户账入账",
                            currentChain, deposit.getContract());
                }

                Notify notify = depositArrivalHook.buildDepositNotify(deposit, currentChain);
                notifyService.save(notify);
                log.info("充值原子入账完成 depositId={}, notifyId={}, amount={} {}",
                        deposit.getId(), notify.getId(), deposit.getAmount(), deposit.getSymbol());
            });
        } catch (DuplicateKeyException dupEx) {
            log.warn("检测到并发重复充值消息，已由唯一索引幂等拦截: {}", dupEx.getMessage());
        } catch (Exception e) {
            log.error("处理充值入账异常", e);
            throw e;
        } finally {
            MDC.remove("logFileName");
            MDC.remove("uuid");
        }
    }
}
