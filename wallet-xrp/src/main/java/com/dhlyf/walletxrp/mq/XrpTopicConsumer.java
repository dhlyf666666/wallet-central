package com.dhlyf.walletxrp.mq;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainTopicConsumerService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletsupport.utils.RedisUtil;
import com.dhlyf.walletxrp.service.XrpChainServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * XRPL Ledger 与 Payment 交易消费者（使用 delivered_amount 防范 Partial Payment 假充值攻击）
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class XrpTopicConsumer implements ChainTopicConsumerService {

    private static final BigDecimal DROPS_DIVISOR = new BigDecimal("1000000");

    private final XrpChainServiceImpl chainService;
    private final KafkaProducer kafkaProducer;
    private final Topic topic;
    private final RedisKey redisKey;
    private final ContractService contractService;
    private final AddressService addressService;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        long ledgerIndex = Long.parseLong(consumerRecord.value());
        try {
            JSONArray txs = chainService.getLedgerTransactions(ledgerIndex);
            for (int i = 0; i < txs.size(); i++) {
                JSONObject tx = txs.getJSONObject(i);
                if (!"Payment".equals(tx.getString("TransactionType"))) {
                    continue;
                }
                tx.put("ledgerIndex", ledgerIndex);
                kafkaProducer.sendMessage(topic.getTx(), tx.toJSONString());
            }
        } catch (Exception e) {
            log.error("[XRP] 处理 Ledger {} 异常: {}", ledgerIndex, e.getMessage());
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(ledgerIndex));
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        try {
            JSONObject tx = JSONObject.parseObject(consumerRecord.value());
            JSONObject meta = tx.containsKey("metaData") ? tx.getJSONObject("metaData") : tx.getJSONObject("meta");
            if (meta == null || !"tesSUCCESS".equals(meta.getString("TransactionResult"))) {
                return;
            }

            String txHash = tx.getString("hash");
            String from = tx.getString("Account");
            String to = tx.getString("Destination");
            long ledgerIndex = tx.getLongValue("ledgerIndex");

            if (!StringUtils.hasText(to) || chainService.getHotWalletAddress().equals(from)) {
                return;
            }
            String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + to);
            if (!StringUtils.hasText(addrJson) || !addressService.isExist(to)) {
                return;
            }

            // 必须优先读取 meta.delivered_amount（防止 XRPL tfPartialPayment 假充值漏洞）
            Object delivered = meta.containsKey("delivered_amount") ? meta.get("delivered_amount") : tx.get("Amount");
            if (delivered instanceof String dropsStr) {
                if ("unavailable".equalsIgnoreCase(dropsStr)) {
                    return;
                }
                BigDecimal amount = new BigDecimal(dropsStr).divide(DROPS_DIVISOR, 6, RoundingMode.DOWN);
                if (amount.compareTo(BigDecimal.ZERO) > 0) {
                    emitDeposit(txHash, from, to, amount, "XRP", "0", 0, ledgerIndex);
                }
            } else if (delivered instanceof JSONObject iouObj) {
                String issuer = iouObj.getString("issuer");
                String currency = iouObj.getString("currency");
                String val = iouObj.getString("value");
                String contractKey = issuer + ":" + currency;
                String contractJson = (String) RedisUtil.get(redisKey.getRedisContractPrefix() + contractKey);
                if (StringUtils.hasText(contractJson) && contractService.isExist(contractKey)) {
                    Coin coin = JSONObject.parseObject(contractJson, Coin.class);
                    emitDeposit(txHash, from, to, new BigDecimal(val), coin.getCoinName(), contractKey, 1, ledgerIndex);
                }
            }
        } catch (Exception e) {
            log.error("[XRP] 解析 Payment 交易异常: {}", e.getMessage(), e);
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
        log.info("[XRP] 检测到充值 hash={}, to={}, amount={} {}", txHash, to, amount, symbol);
    }
}
