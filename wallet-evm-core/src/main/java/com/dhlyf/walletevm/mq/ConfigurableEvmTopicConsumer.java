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
import org.web3j.protocol.core.methods.response.Transaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.utils.Numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;

/**
 * 通用 EVM 区块与交易回执消费者（支持原生主链币与 ERC-20 标准代币充值识别）
 */
@Slf4j
@RequiredArgsConstructor
public class ConfigurableEvmTopicConsumer implements ChainTopicConsumerService {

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

            String from = tx.getFrom();
            String to = tx.getTo();
            if (to == null || (from != null && from.equalsIgnoreCase(chainService.getHotWalletAddress()))) {
                return;
            }

            String input = tx.getInput();
            if (input != null && !input.equals("0x") && input.length() >= 138 && input.startsWith("0xa9059cbb")) {
                String tokenTo = "0x" + input.substring(34, 74);
                BigInteger tokenValue = Numeric.toBigInt(input.substring(74));
                String contractJson = (String) RedisUtil.get(redisKey.getRedisContractPrefix() + to.toLowerCase());
                String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + tokenTo.toLowerCase());

                if (StringUtils.hasText(contractJson) && StringUtils.hasText(addrJson)
                        && contractService.isExist(to) && addressService.isExist(tokenTo)) {
                    Coin coin = JSONObject.parseObject(contractJson, Coin.class);
                    BigDecimal amount = new BigDecimal(tokenValue)
                            .divide(BigDecimal.TEN.pow(coin.getCoinDecimals()), coin.getCoinDecimals(), RoundingMode.DOWN);

                    JSONObject dep = new JSONObject();
                    dep.put("txHash", hash);
                    dep.put("toAddress", tokenTo);
                    dep.put("fromAddress", from);
                    dep.put("amount", amount);
                    dep.put("symbol", coin.getCoinName());
                    dep.put("contract", to);
                    dep.put("transactionType", 1);
                    dep.put("blockNumber", blockNumber);
                    kafkaProducer.sendMessage(topic.getDeposit(), dep.toJSONString());
                    log.info("[{}] 检测到代币充值 hash={}, to={}, amount={} {}",
                            properties.getChain(), hash, tokenTo, amount, coin.getCoinName());
                }
            } else if (input == null || input.equals("0x")) {
                String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + to.toLowerCase());
                if (StringUtils.hasText(addrJson) && addressService.isExist(to)) {
                    BigDecimal amount = new BigDecimal(tx.getValue()).divide(WEI_DIVISOR, 18, RoundingMode.DOWN);
                    if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                        return;
                    }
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
        } catch (Exception e) {
            log.error("[{}] 解析交易回执异常: {}", properties.getChain(), e.getMessage(), e);
        }
    }
}
