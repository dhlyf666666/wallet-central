package com.dhlyf.walletbsc.mq;

import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletbsc.util.EthUtil;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainTopicConsumerService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletsupport.utils.RedisUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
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
import java.util.UUID;

@Component
@Slf4j
public class ETHChainTopicConsumer implements ChainTopicConsumerService {

    private static final String BEP20_TRANSFER_TOPIC =
            "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef";
    private static final BigDecimal WEI_DIVISOR = new BigDecimal("1000000000000000000");

    @Autowired
    private KafkaProducer kafkaProducer;
    @Autowired
    private ContractService contractService;
    @Autowired
    private AddressService addressService;
    @Autowired
    private Topic topic;
    @Autowired
    private RedisKey redisKey;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        MDC.put("logFileName", "block_number");
        MDC.put("uuid", UUID.randomUUID().toString().replace("-", ""));
        String message = consumerRecord.value();
        try {
            long blockNumber = Long.parseLong(message);
            List<EthBlock.TransactionResult> transactionResults = EthUtil.transactionResult(blockNumber);
            if (!CollectionUtils.isEmpty(transactionResults)) {
                log.info("块 {} 中交易数量 {}", blockNumber, transactionResults.size());
                for (EthBlock.TransactionResult transactionResult : transactionResults) {
                    EthBlock.TransactionObject transaction = (EthBlock.TransactionObject) transactionResult.get();
                    JSONObject jsonObject = new JSONObject();
                    jsonObject.put("hash", transaction.getHash());
                    jsonObject.put("blockNumber", blockNumber);
                    kafkaProducer.sendMessage(topic.getTx(), jsonObject.toString());
                }
            }
        } catch (Exception e) {
            log.error("{} 处理块高异常", message, e);
            throw e;
        } finally {
            MDC.remove("logFileName");
            MDC.remove("uuid");
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        MDC.put("logFileName", "tx");
        MDC.put("uuid", UUID.randomUUID().toString().replace("-", ""));
        String message = consumerRecord.value();
        try {
            JSONObject mqObject = JSONObject.parseObject(message);
            String hash = mqObject.getString("hash");
            long blockNumber = mqObject.getLongValue("blockNumber");

            Transaction transaction = EthUtil.getTransactionByHash(hash);
            EthGetTransactionReceipt transactionReceipt = EthUtil.ethGetTransactionReceipt(hash);
            if (transaction == null || transactionReceipt.getTransactionReceipt().isEmpty()) {
                return;
            }
            TransactionReceipt receipt = transactionReceipt.getTransactionReceipt().get();
            if (!"0x1".equals(receipt.getStatus())) {
                return;
            }

            String hotAddr = EthUtil.getHotWalletAddress();
            String from = transaction.getFrom();
            String to = transaction.getTo();
            BigInteger value = transaction.getValue();

            // 1. 原生 BNB 转账识别
            if (to != null && value != null && value.compareTo(BigInteger.ZERO) > 0
                    && (from == null || !from.equalsIgnoreCase(hotAddr))) {
                String toAddressKey = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + to.toLowerCase());
                if (StringUtils.hasText(toAddressKey) && addressService.isExist(to)) {
                    BigDecimal valueBnb = new BigDecimal(value).divide(WEI_DIVISOR, 18, RoundingMode.DOWN);
                    if (valueBnb.compareTo(BigDecimal.ZERO) > 0) {
                        JSONObject jsonObject = new JSONObject();
                        jsonObject.put("txHash", hash);
                        jsonObject.put("toAddress", to);
                        jsonObject.put("fromAddress", from);
                        jsonObject.put("amount", valueBnb);
                        jsonObject.put("symbol", "BNB");
                        jsonObject.put("contract", "0");
                        jsonObject.put("transactionType", 0);
                        jsonObject.put("blockNumber", blockNumber);
                        kafkaProducer.sendMessage(topic.getDeposit(), jsonObject.toString());
                        log.info("[BNB] 检测到 BNB 充值 hash={}, to={}, amount={}", hash, to, valueBnb);
                    }
                }
            }

            // 2. BEP-20 代币充值识别：严格解析回执 Logs 中的 Transfer 事件，防御 return false 假充值漏洞
            List<Log> logs = receipt.getLogs();
            if (!CollectionUtils.isEmpty(logs)) {
                for (Log evmLog : logs) {
                    if (evmLog.isRemoved()) {
                        continue;
                    }
                    List<String> topics = evmLog.getTopics();
                    if (topics == null || topics.size() != 3
                            || !BEP20_TRANSFER_TOPIC.equalsIgnoreCase(topics.get(0))
                            || topics.get(1).length() < 42
                            || topics.get(2).length() < 42) {
                        continue;
                    }
                    String contractAddress = evmLog.getAddress();
                    String tokenFrom = "0x" + topics.get(1).substring(topics.get(1).length() - 40);
                    String tokenTo = "0x" + topics.get(2).substring(topics.get(2).length() - 40);
                    if (contractAddress == null || tokenFrom.equalsIgnoreCase(hotAddr)) {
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

                    String contractKey = (String) RedisUtil.get(redisKey.getRedisContractPrefix() + contractAddress.toLowerCase());
                    String toAddressKey = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + tokenTo.toLowerCase());
                    if (StringUtils.hasText(contractKey) && StringUtils.hasText(toAddressKey)
                            && contractService.isExist(contractAddress) && addressService.isExist(tokenTo)) {
                        Coin coin = JSONObject.parseObject(contractKey, Coin.class);
                        int decimals = (coin.getCoinDecimals() == null || coin.getCoinDecimals() < 0)
                                ? 18 : coin.getCoinDecimals();
                        BigDecimal readableTokenValue = new BigDecimal(tokenValue)
                                .divide(BigDecimal.TEN.pow(decimals), decimals, RoundingMode.DOWN);
                        if (readableTokenValue.compareTo(BigDecimal.ZERO) <= 0) {
                            continue;
                        }
                        JSONObject jsonObject = new JSONObject();
                        jsonObject.put("txHash", hash);
                        jsonObject.put("toAddress", tokenTo);
                        jsonObject.put("fromAddress", tokenFrom);
                        jsonObject.put("amount", readableTokenValue);
                        jsonObject.put("symbol", coin.getCoinName());
                        jsonObject.put("contract", contractAddress);
                        jsonObject.put("transactionType", 1);
                        jsonObject.put("blockNumber", blockNumber);
                        kafkaProducer.sendMessage(topic.getDeposit(), jsonObject.toString());
                        log.info("[BNB] 检测到 BEP-20 Event 充值 hash={}, to={}, amount={} {}",
                                hash, tokenTo, readableTokenValue, coin.getCoinName());
                    }
                }
            }
        } finally {
            MDC.remove("logFileName");
            MDC.remove("uuid");
        }
    }
}
