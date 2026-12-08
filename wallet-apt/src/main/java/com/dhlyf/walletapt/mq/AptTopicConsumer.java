package com.dhlyf.walletapt.mq;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletapt.service.AptChainServiceImpl;
import com.dhlyf.walletdao.mybatis.orm.Coin;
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
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Aptos 区块与 user_transaction 消费者（识别 aptos_account::transfer / coin::transfer / transfer_coins）
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AptTopicConsumer implements ChainTopicConsumerService {

    private static final BigDecimal OCTAS_DIVISOR = new BigDecimal("100000000");

    private final AptChainServiceImpl chainService;
    private final KafkaProducer kafkaProducer;
    private final Topic topic;
    private final RedisKey redisKey;
    private final ContractService contractService;
    private final AddressService addressService;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        long blockHeight = Long.parseLong(consumerRecord.value());
        try {
            JSONArray txs = chainService.getBlockTransactions(blockHeight);
            for (int i = 0; i < txs.size(); i++) {
                JSONObject tx = txs.getJSONObject(i);
                if (!"user_transaction".equals(tx.getString("type")) || !tx.getBooleanValue("success")) {
                    continue;
                }
                tx.put("blockHeight", blockHeight);
                kafkaProducer.sendMessage(topic.getTx(), tx.toJSONString());
            }
        } catch (Exception e) {
            log.error("[APT] 处理区块 {} 异常: {}", blockHeight, e.getMessage());
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(blockHeight));
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        try {
            JSONObject tx = JSONObject.parseObject(consumerRecord.value());
            String txHash = tx.getString("hash");
            String sender = tx.getString("sender");
            long blockHeight = tx.getLongValue("blockHeight");
            if (sender != null && sender.equalsIgnoreCase(chainService.getHotWalletAddress())) {
                return;
            }

            JSONObject payload = tx.getJSONObject("payload");
            if (payload == null || !"entry_function_payload".equals(payload.getString("type"))) {
                return;
            }
            String fn = payload.getString("function");
            JSONArray args = payload.getJSONArray("arguments");
            if (fn == null || args == null || args.size() < 2) {
                return;
            }

            String recipient = normalizeAptAddress(args.getString(0));
            BigDecimal rawAmount = new BigDecimal(args.getString(1));
            if (rawAmount.compareTo(BigDecimal.ZERO) <= 0) {
                return;
            }

            String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + recipient.toLowerCase());
            if (!StringUtils.hasText(addrJson) || !addressService.isExist(recipient)) {
                return;
            }

            if ("0x1::aptos_account::transfer".equals(fn)) {
                BigDecimal amount = rawAmount.divide(OCTAS_DIVISOR, 8, RoundingMode.DOWN);
                emitDeposit(txHash, sender, recipient, amount, "APT", "0", 0, blockHeight);
            } else if ("0x1::coin::transfer".equals(fn) || "0x1::aptos_account::transfer_coins".equals(fn)) {
                JSONArray typeArgs = payload.getJSONArray("type_arguments");
                if (typeArgs == null || typeArgs.isEmpty()) {
                    return;
                }
                String coinType = typeArgs.getString(0);
                if (AptChainServiceImpl.NATIVE_APT_COIN.equals(coinType)) {
                    BigDecimal amount = rawAmount.divide(OCTAS_DIVISOR, 8, RoundingMode.DOWN);
                    emitDeposit(txHash, sender, recipient, amount, "APT", "0", 0, blockHeight);
                } else {
                    String contractJson = (String) RedisUtil.get(redisKey.getRedisContractPrefix() + coinType);
                    if (StringUtils.hasText(contractJson) && contractService.isExist(coinType)) {
                        Coin coin = JSONObject.parseObject(contractJson, Coin.class);
                        BigDecimal amount = rawAmount.divide(BigDecimal.TEN.pow(coin.getCoinDecimals()),
                                coin.getCoinDecimals(), RoundingMode.DOWN);
                        emitDeposit(txHash, sender, recipient, amount, coin.getCoinName(), coinType, 1, blockHeight);
                    }
                }
            }
        } catch (Exception e) {
            log.error("[APT] 解析交易异常: {}", e.getMessage(), e);
        }
    }

    private static String normalizeAptAddress(String rawAddr) {
        if (rawAddr == null) {
            return "";
        }
        String hex = rawAddr.startsWith("0x") ? rawAddr.substring(2) : rawAddr;
        if (hex.length() < 64) {
            hex = "0".repeat(64 - hex.length()) + hex;
        }
        return "0x" + hex.toLowerCase();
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
        log.info("[APT] 检测到充值 hash={}, to={}, amount={} {}", txHash, to, amount, symbol);
    }
}
