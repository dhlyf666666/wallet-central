package com.dhlyf.walletsol.mq;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainTopicConsumerService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletsol.service.SolChainServiceImpl;
import com.dhlyf.walletsupport.utils.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;

/**
 * Solana 区块与交易指令消费者（支持 SystemProgram SOL 转账与 SPL Token transfer / transferChecked 识别）
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SolTopicConsumer implements ChainTopicConsumerService {

    private static final BigDecimal LAMPORTS_DIVISOR = new BigDecimal("1000000000");

    private final SolChainServiceImpl chainService;
    private final KafkaProducer kafkaProducer;
    private final Topic topic;
    private final RedisKey redisKey;
    private final ContractService contractService;
    private final AddressService addressService;

    @Override
    public void Topic_BLOCK_NUMBER(ConsumerRecord<String, String> consumerRecord) {
        long slot = Long.parseLong(consumerRecord.value());
        try {
            JSONObject block = chainService.getConfirmedBlock(slot);
            if (block == null) {
                return;
            }
            JSONArray txs = block.getJSONArray("transactions");
            if (txs == null || txs.isEmpty()) {
                return;
            }
            for (int i = 0; i < txs.size(); i++) {
                JSONObject txEntry = txs.getJSONObject(i);
                JSONObject meta = txEntry.getJSONObject("meta");
                if (meta == null || meta.get("err") != null) {
                    continue;
                }
                txEntry.put("slot", slot);
                kafkaProducer.sendMessage(topic.getTx(), txEntry.toJSONString());
            }
        } catch (Exception e) {
            log.error("[SOL] 处理 Slot {} 异常: {}", slot, e.getMessage());
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(slot));
        }
    }

    @Override
    public void Topic_TX(ConsumerRecord<String, String> consumerRecord) {
        try {
            JSONObject txEntry = JSONObject.parseObject(consumerRecord.value());
            long slot = txEntry.getLongValue("slot");
            JSONObject transaction = txEntry.getJSONObject("transaction");
            JSONObject meta = txEntry.getJSONObject("meta");
            if (transaction == null || meta == null) {
                return;
            }
            JSONArray signatures = transaction.getJSONArray("signatures");
            if (signatures == null || signatures.isEmpty()) {
                return;
            }
            String txHash = signatures.getString(0);

            JSONObject message = transaction.getJSONObject("message");
            if (message == null) {
                return;
            }

            // 建立 TokenAccount -> (owner, mint) 映射（由 postTokenBalances 提供）
            Map<String, String> ataToOwner = new HashMap<>();
            Map<String, String> ataToMint = new HashMap<>();
            JSONArray accountKeys = message.getJSONArray("accountKeys");
            JSONArray postTokenBalances = meta.getJSONArray("postTokenBalances");
            if (accountKeys != null && postTokenBalances != null) {
                for (int i = 0; i < postTokenBalances.size(); i++) {
                    JSONObject tb = postTokenBalances.getJSONObject(i);
                    int idx = tb.getIntValue("accountIndex");
                    if (idx >= 0 && idx < accountKeys.size()) {
                        Object keyObj = accountKeys.get(idx);
                        String acctPubkey = keyObj instanceof JSONObject jo ? jo.getString("pubkey") : String.valueOf(keyObj);
                        if (StringUtils.hasText(tb.getString("owner"))) {
                            ataToOwner.put(acctPubkey, tb.getString("owner"));
                        }
                        if (StringUtils.hasText(tb.getString("mint"))) {
                            ataToMint.put(acctPubkey, tb.getString("mint"));
                        }
                    }
                }
            }

            JSONArray instructions = message.getJSONArray("instructions");
            if (instructions != null) {
                for (int i = 0; i < instructions.size(); i++) {
                    processInstruction(txHash, slot, instructions.getJSONObject(i), ataToOwner, ataToMint);
                }
            }
        } catch (Exception e) {
            log.error("[SOL] 解析交易异常: {}", e.getMessage(), e);
        }
    }

    private void processInstruction(String txHash, long slot, JSONObject ix,
                                    Map<String, String> ataToOwner, Map<String, String> ataToMint) {
        String program = ix.getString("program");
        JSONObject parsed = ix.getJSONObject("parsed");
        if (parsed == null) {
            return;
        }
        String type = parsed.getString("type");
        JSONObject info = parsed.getJSONObject("info");
        if (info == null) {
            return;
        }

        if ("system".equals(program) && "transfer".equals(type)) {
            String from = info.getString("source");
            String to = info.getString("destination");
            long lamports = info.getLongValue("lamports");
            if (to == null || lamports <= 0 || to.equals(from) || chainService.getHotWalletAddress().equals(from)) {
                return;
            }
            String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + to);
            if (StringUtils.hasText(addrJson) && addressService.isExist(to)) {
                BigDecimal amount = new BigDecimal(lamports).divide(LAMPORTS_DIVISOR, 9, RoundingMode.DOWN);
                emitDeposit(txHash, from, to, amount, "SOL", "0", 0, slot);
            }
        } else if ("spl-token".equals(program) && ("transfer".equals(type) || "transferChecked".equals(type))) {
            String destAta = info.getString("destination");
            String authority = info.getString("authority");
            if (destAta == null || chainService.getHotWalletAddress().equals(authority)) {
                return;
            }
            String owner = ataToOwner.getOrDefault(destAta, destAta);
            String mint = info.getString("mint");
            if (!StringUtils.hasText(mint)) {
                mint = ataToMint.get(destAta);
            }
            if (!StringUtils.hasText(mint)) {
                return;
            }
            String contractJson = (String) RedisUtil.get(redisKey.getRedisContractPrefix() + mint);
            String addrJson = (String) RedisUtil.get(redisKey.getRedisAddressPrefix() + owner);
            if (StringUtils.hasText(contractJson) && StringUtils.hasText(addrJson)
                    && contractService.isExist(mint) && addressService.isExist(owner)) {
                Coin coin = JSONObject.parseObject(contractJson, Coin.class);
                BigDecimal amount;
                if (info.containsKey("tokenAmount")) {
                    amount = new BigDecimal(info.getJSONObject("tokenAmount").getString("uiAmountString"));
                } else {
                    BigDecimal rawAmt = new BigDecimal(info.getString("amount"));
                    amount = rawAmt.divide(BigDecimal.TEN.pow(coin.getCoinDecimals()), coin.getCoinDecimals(), RoundingMode.DOWN);
                }
                emitDeposit(txHash, authority, owner, amount, coin.getCoinName(), mint, 1, slot);
            }
        }
    }

    private void emitDeposit(String txHash, String from, String to, BigDecimal amount,
                             String symbol, String contract, int txType, long slot) {
        JSONObject dep = new JSONObject();
        dep.put("txHash", txHash);
        dep.put("fromAddress", from);
        dep.put("toAddress", to);
        dep.put("amount", amount);
        dep.put("symbol", symbol);
        dep.put("contract", contract);
        dep.put("transactionType", txType);
        dep.put("blockNumber", slot);
        kafkaProducer.sendMessage(topic.getDeposit(), dep.toJSONString());
        log.info("[SOL] 检测到充值 txHash={}, to={}, amount={} {}", txHash, to, amount, symbol);
    }
}
