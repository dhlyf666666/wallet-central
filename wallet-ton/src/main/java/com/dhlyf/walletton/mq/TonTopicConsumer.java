package com.dhlyf.walletton.mq;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainTopicConsumerService;
import com.dhlyf.walletsupport.utils.RedisUtil;
import com.dhlyf.walletton.service.TonChainServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * TON Masterchain / Workchain Shard 区块与入账消息消费者
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TonTopicConsumer implements ChainTopicConsumerService {

    private static final BigDecimal NANOTON_DIVISOR = new BigDecimal("1000000000");

    private final TonChainServiceImpl chainService;
    private final KafkaProducer kafkaProducer;
    private final Topic topic;
    private final RedisKey redisKey;
    private final AddressService addressService;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        long mcSeqno = Long.parseLong(consumerRecord.value());
        try {
            JSONArray shardTxs = chainService.getMasterchainShardTransactions(mcSeqno);
            for (int i = 0; i < shardTxs.size(); i++) {
                JSONObject txRef = shardTxs.getJSONObject(i);
                String account = txRef.getString("account");
                if (!StringUtils.hasText(account)) {
                    continue;
                }
                // 仅当受影响账户在本地监控地址池中时拉取完整交易详情，大幅降低 RPC 负载
                String cached = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + account);
                if (StringUtils.hasText(cached)) {
                    kafkaProducer.sendMessage(topic.getTx(), txRef.toJSONString());
                }
            }
        } catch (Exception e) {
            log.error("[TON] 处理 Masterchain 区块 {} 异常: {}", mcSeqno, e.getMessage());
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(mcSeqno));
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        try {
            JSONObject txRef = JSONObject.parseObject(consumerRecord.value());
            String account = txRef.getString("account");
            String lt = txRef.getString("lt");
            String hash = txRef.getString("hash");
            long mcSeqno = txRef.getLongValue("mcSeqno");

            JSONArray details = chainService.fetchAccountTransactionDetail(account, lt, hash);
            for (int i = 0; i < details.size(); i++) {
                JSONObject tx = details.getJSONObject(i);
                JSONObject inMsg = tx.getJSONObject("in_msg");
                if (inMsg == null) {
                    continue;
                }
                String source = inMsg.getString("source");
                String destination = inMsg.getString("destination");
                String valueStr = inMsg.getString("value");
                if (!StringUtils.hasText(destination) || !StringUtils.hasText(valueStr)
                        || chainService.getHotWalletAddress().equals(source)) {
                    continue;
                }
                BigDecimal nanoVal = new BigDecimal(valueStr);
                if (nanoVal.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                if (addressService.isExist(destination)) {
                    BigDecimal amount = nanoVal.divide(NANOTON_DIVISOR, 9, RoundingMode.DOWN);
                    String txHash = tx.getJSONObject("transaction_id") != null
                            ? tx.getJSONObject("transaction_id").getString("hash") : hash;

                    JSONObject dep = new JSONObject();
                    dep.put("txHash", txHash);
                    dep.put("fromAddress", source);
                    dep.put("toAddress", destination);
                    dep.put("amount", amount);
                    dep.put("symbol", "TON");
                    dep.put("contract", "0");
                    dep.put("transactionType", 0);
                    dep.put("blockNumber", mcSeqno);
                    kafkaProducer.sendMessage(topic.getDeposit(), dep.toJSONString());
                    log.info("[TON] 检测到 TON 充值 hash={}, to={}, amount={} TON", txHash, destination, amount);
                }
            }
        } catch (Exception e) {
            log.error("[TON] 解析交易消息异常: {}", e.getMessage(), e);
        }
    }
}
