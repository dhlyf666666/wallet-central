package com.dhlyf.walletdoge.mq;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdoge.service.DogeChainServiceImpl;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainTopicConsumerService;
import com.dhlyf.walletsupport.utils.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;

/**
 * Dogecoin 区块与 UTXO vout 充值消费者
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class DogeTopicConsumer implements ChainTopicConsumerService {

    private final DogeChainServiceImpl chainService;
    private final KafkaProducer kafkaProducer;
    private final Topic topic;
    private final RedisKey redisKey;
    private final AddressService addressService;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        long height = Long.parseLong(consumerRecord.value());
        try {
            JSONArray txs = chainService.getBlockTransactions(height);
            for (int i = 0; i < txs.size(); i++) {
                JSONObject tx = txs.getJSONObject(i);
                tx.put("blockHeight", height);
                kafkaProducer.sendMessage(topic.getTx(), tx.toJSONString());
            }
        } catch (Exception e) {
            log.error("[DOGE] 处理区块 {} 异常: {}", height, e.getMessage());
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(height));
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        try {
            JSONObject tx = JSONObject.parseObject(consumerRecord.value());
            String txid = tx.getString("txid");
            long height = tx.getLongValue("blockHeight");
            JSONArray vouts = tx.getJSONArray("vout");
            if (vouts == null) {
                return;
            }
            for (int i = 0; i < vouts.size(); i++) {
                JSONObject vout = vouts.getJSONObject(i);
                BigDecimal value = vout.getBigDecimal("value");
                if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                JSONObject spk = vout.getJSONObject("scriptPubKey");
                if (spk == null) {
                    continue;
                }
                String toAddr = spk.getString("address");
                if (!StringUtils.hasText(toAddr) && spk.getJSONArray("addresses") != null
                        && !spk.getJSONArray("addresses").isEmpty()) {
                    toAddr = spk.getJSONArray("addresses").getString(0);
                }
                if (!StringUtils.hasText(toAddr) || chainService.getHotWalletAddress().equals(toAddr)) {
                    continue;
                }
                String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + toAddr);
                if (StringUtils.hasText(addrJson) && addressService.isExist(toAddr)) {
                    JSONObject dep = new JSONObject();
                    dep.put("txHash", txid);
                    dep.put("fromAddress", "");
                    dep.put("toAddress", toAddr);
                    dep.put("amount", value);
                    dep.put("symbol", "DOGE");
                    dep.put("contract", "0");
                    dep.put("transactionType", 0);
                    dep.put("blockNumber", height);
                    kafkaProducer.sendMessage(topic.getDeposit(), dep.toJSONString());
                    log.info("[DOGE] 检测到 DOGE 充值 txid={}, to={}, amount={} DOGE", txid, toAddr, value);
                }
            }
        } catch (Exception e) {
            log.error("[DOGE] 解析交易异常: {}", e.getMessage(), e);
        }
    }
}
