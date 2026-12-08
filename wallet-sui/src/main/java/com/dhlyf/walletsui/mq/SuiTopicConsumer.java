package com.dhlyf.walletsui.mq;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainTopicConsumerService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletsui.service.SuiChainServiceImpl;
import com.dhlyf.walletsupport.utils.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Sui Checkpoint 与 BalanceChange 消费者（支持 0x2::sui::SUI 与任意 Move Coin 充值入账识别）
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SuiTopicConsumer implements ChainTopicConsumerService {

    private static final BigDecimal MIST_DIVISOR = new BigDecimal("1000000000");

    private final SuiChainServiceImpl chainService;
    private final KafkaProducer kafkaProducer;
    private final Topic topic;
    private final RedisKey redisKey;
    private final ContractService contractService;
    private final AddressService addressService;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        long checkpointSeq = Long.parseLong(consumerRecord.value());
        try {
            JSONArray txBlocks = chainService.getCheckpointTransactionBlocks(checkpointSeq);
            for (int i = 0; i < txBlocks.size(); i++) {
                JSONObject txBlock = txBlocks.getJSONObject(i);
                txBlock.put("checkpoint", checkpointSeq);
                kafkaProducer.sendMessage(topic.getTx(), txBlock.toJSONString());
            }
        } catch (Exception e) {
            log.error("[SUI] 处理 Checkpoint {} 异常: {}", checkpointSeq, e.getMessage());
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(checkpointSeq));
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        try {
            JSONObject txBlock = JSONObject.parseObject(consumerRecord.value());
            String digest = txBlock.getString("digest");
            long checkpoint = txBlock.getLongValue("checkpoint");

            JSONObject effects = txBlock.getJSONObject("effects");
            if (effects == null || effects.getJSONObject("status") == null
                    || !"success".equalsIgnoreCase(effects.getJSONObject("status").getString("status"))) {
                return;
            }

            String sender = "";
            if (txBlock.getJSONObject("transaction") != null
                    && txBlock.getJSONObject("transaction").getJSONObject("data") != null) {
                sender = txBlock.getJSONObject("transaction").getJSONObject("data").getString("sender");
            }
            if (sender != null && sender.equalsIgnoreCase(chainService.getHotWalletAddress())) {
                return;
            }

            JSONArray balanceChanges = txBlock.getJSONArray("balanceChanges");
            if (balanceChanges == null) {
                return;
            }

            for (int i = 0; i < balanceChanges.size(); i++) {
                JSONObject change = balanceChanges.getJSONObject(i);
                JSONObject ownerObj = change.getJSONObject("owner");
                if (ownerObj == null || !ownerObj.containsKey("AddressOwner")) {
                    continue;
                }
                String recipient = ownerObj.getString("AddressOwner");
                BigDecimal rawDelta = new BigDecimal(change.getString("amount"));
                if (rawDelta.compareTo(BigDecimal.ZERO) <= 0 || recipient.equalsIgnoreCase(sender)) {
                    continue;
                }

                String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + recipient.toLowerCase());
                if (!StringUtils.hasText(addrJson) || !addressService.isExist(recipient)) {
                    continue;
                }

                String coinType = change.getString("coinType");
                if (SuiChainServiceImpl.NATIVE_SUI_COIN_TYPE.equals(coinType) || "0x0000000000000000000000000000000000000000000000000000000000000002::sui::SUI".equals(coinType)) {
                    BigDecimal amount = rawDelta.divide(MIST_DIVISOR, 9, RoundingMode.DOWN);
                    emitDeposit(digest, sender, recipient, amount, "SUI", "0", 0, checkpoint);
                } else if (StringUtils.hasText(coinType)) {
                    String contractJson = (String) RedisUtil.get(redisKey.getRedisContractPrefix() + coinType);
                    if (StringUtils.hasText(contractJson) && contractService.isExist(coinType)) {
                        Coin coin = JSONObject.parseObject(contractJson, Coin.class);
                        BigDecimal amount = rawDelta.divide(BigDecimal.TEN.pow(coin.getCoinDecimals()),
                                coin.getCoinDecimals(), RoundingMode.DOWN);
                        emitDeposit(digest, sender, recipient, amount, coin.getCoinName(), coinType, 1, checkpoint);
                    }
                }
            }
        } catch (Exception e) {
            log.error("[SUI] 解析交易区块异常: {}", e.getMessage(), e);
        }
    }

    private void emitDeposit(String txHash, String from, String to, BigDecimal amount,
                             String symbol, String contract, int txType, long blockNumber) {
        JSONObject dep = new JSONObject();
        dep.put("txHash", txHash);
        dep.put("fromAddress", from);
        dep.put("toAddress", to);
        dep.put("amount", amount);
        dep.put("symbol", symbol);
        dep.put("contract", contract);
        dep.put("transactionType", txType);
        dep.put("blockNumber", blockNumber);
        kafkaProducer.sendMessage(topic.getDeposit(), dep.toJSONString());
        log.info("[SUI] 检测到充值 digest={}, to={}, amount={} {}", txHash, to, amount, symbol);
    }
}
