package com.dhlyf.walletevm.mq;

import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletevm.config.EvmWalletProperties;
import com.dhlyf.walletevm.service.ConfigurableEvmChainService;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainTopicConsumerService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletsupport.utils.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import org.web3j.protocol.core.methods.response.EthBlock;
import org.web3j.protocol.core.methods.response.EthGetTransactionReceipt;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.protocol.core.methods.response.Transaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.utils.Numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;

/**
 * 通用 EVM 区块与交易回执消费者：
 * 严格基于交易回执 receipt.getLogs() 中的 Transfer(address,address,uint256) 事件识别 ERC-20 入账，
 * 彻底防御非 Revert 型代币 return false 假充值漏洞，并原生支持合约批量出金/多签/transferFrom 充值入账。
 */
@Slf4j
@RequiredArgsConstructor
public class ConfigurableEvmTopicConsumer implements ChainTopicConsumerService {

    private static final String ERC20_TRANSFER_TOPIC =
            "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef";
    private static final BigDecimal WEI_DIVISOR = new BigDecimal("1000000000000000000");

    private final EvmWalletProperties properties;
    private final ConfigurableEvmChainService chainService;
    private final KafkaProducer kafkaProducer;
    private final Topic topic;
    private final RedisKey redisKey;
    private final ContractService contractService;
    private final AddressService addressService;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        long blockNumber = Long.parseLong(consumerRecord.value());
        try {
            List<EthBlock.TransactionResult> txs = chainService.getBlockTransactions(blockNumber);
            if (CollectionUtils.isEmpty(txs)) {
                return;
            }
            for (EthBlock.TransactionResult txResult : txs) {
                EthBlock.TransactionObject tx = (EthBlock.TransactionObject) txResult.get();
                JSONObject mq = new JSONObject();
                mq.put("blockNumber", blockNumber);
                mq.put("hash", tx.getHash());
                kafkaProducer.sendMessage(topic.getTx(), mq.toJSONString());
            }
        } catch (Exception e) {
            log.error("[{}] 处理区块 {} 异常: {}", properties.getChain(), blockNumber, e.getMessage());
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(blockNumber));
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        try {
            JSONObject mq = JSONObject.parseObject(consumerRecord.value());
            String hash = mq.getString("hash");
            long blockNumber = mq.getLongValue("blockNumber");

            Transaction tx = chainService.getTransactionByHash(hash);
            EthGetTransactionReceipt receiptResp = chainService.getTransactionReceipt(hash);
            if (tx == null || receiptResp.getTransactionReceipt().isEmpty()) {
                return;
            }
            TransactionReceipt receipt = receiptResp.getTransactionReceipt().get();
            if (!"0x1".equals(receipt.getStatus())) {
                return;
            }

            String hotAddr = chainService.getHotWalletAddress();
            String from = tx.getFrom();
            String to = tx.getTo();

            // 1. 原生主链币入账检测（校验 tx.getValue() > 0）
            if (to != null && tx.getValue() != null && tx.getValue().compareTo(BigInteger.ZERO) > 0
                    && (from == null || !from.equalsIgnoreCase(hotAddr))) {
                String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + to.toLowerCase());
                if (StringUtils.hasText(addrJson) && addressService.isExist(to)) {
                    BigDecimal amount = new BigDecimal(tx.getValue()).divide(WEI_DIVISOR, 18, RoundingMode.DOWN);
                    if (amount.compareTo(BigDecimal.ZERO) > 0) {
                        String mainSymbol = properties.getChain().getMainSymbol();
                        JSONObject dep = new JSONObject();
                        dep.put("txHash", hash);
                        dep.put("toAddress", to);
                        dep.put("fromAddress", from);
                        dep.put("amount", amount);
                        dep.put("symbol", mainSymbol);
                        dep.put("contract", "0");
                        dep.put("transactionType", 0);
                        dep.put("blockNumber", blockNumber);
                        kafkaProducer.sendMessage(topic.getDeposit(), dep.toJSONString());
                        log.info("[{}] 检测到主链币充值 hash={}, to={}, amount={} {}",
                                properties.getChain(), hash, to, amount, mainSymbol);
                    }
                }
            }

            // 2. ERC-20 标准代币入账检测（仅信任链上回执 Event Logs 中的真实 Transfer 事件，杜绝假充值）
            List<Log> logs = receipt.getLogs();
            if (!CollectionUtils.isEmpty(logs)) {
                for (Log evmLog : logs) {
                    if (evmLog.isRemoved()) {
                        continue;
                    }
                    List<String> topics = evmLog.getTopics();
                    if (topics == null || topics.size() != 3
                            || !ERC20_TRANSFER_TOPIC.equalsIgnoreCase(topics.get(0))
                            || topics.get(1).length() < 42
                            || topics.get(2).length() < 42) {
                        continue;
                    }
                    String contractAddr = evmLog.getAddress();
                    String tokenFrom = "0x" + topics.get(1).substring(topics.get(1).length() - 40);
                    String tokenTo = "0x" + topics.get(2).substring(topics.get(2).length() - 40);
                    if (contractAddr == null || tokenFrom.equalsIgnoreCase(hotAddr)) {
                        continue;
                    }
                    String rawData = evmLog.getData();
                    if (rawData == null || rawData.length() <= 2) {
                        continue;
                    }
                    BigInteger tokenValue = Numeric.toBigInt(rawData);
                    if (tokenValue.compareTo(BigInteger.ZERO) <= 0) {
                        continue;
                    }

                    String contractJson = (String) RedisUtil.get(redisKey.getRedisContractPrefix() + contractAddr.toLowerCase());
                    String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + tokenTo.toLowerCase());
                    if (StringUtils.hasText(contractJson) && StringUtils.hasText(addrJson)
                            && contractService.isExist(contractAddr) && addressService.isExist(tokenTo)) {
                        Coin coin = JSONObject.parseObject(contractJson, Coin.class);
                        int decimals = (coin.getCoinDecimals() == null || coin.getCoinDecimals() < 0)
                                ? 18 : coin.getCoinDecimals();
                        BigDecimal amount = new BigDecimal(tokenValue)
                                .divide(BigDecimal.TEN.pow(decimals), decimals, RoundingMode.DOWN);
                        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                            continue;
                        }
                        JSONObject dep = new JSONObject();
                        dep.put("txHash", hash);
                        dep.put("toAddress", tokenTo);
                        dep.put("fromAddress", tokenFrom);
                        dep.put("amount", amount);
                        dep.put("symbol", coin.getCoinName());
                        dep.put("contract", contractAddr);
                        dep.put("transactionType", 1);
                        dep.put("blockNumber", blockNumber);
                        kafkaProducer.sendMessage(topic.getDeposit(), dep.toJSONString());
                        log.info("[{}] 检测到 ERC-20 Event 充值 hash={}, to={}, amount={} {}",
                                properties.getChain(), hash, tokenTo, amount, coin.getCoinName());
                    }
                }
            }
        } catch (Exception e) {
            log.error("[{}] 解析交易回执异常: {}", properties.getChain(), e.getMessage(), e);
        }
    }
}
