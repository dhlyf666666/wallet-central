package com.dhlyf.walletcold.controller;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletmodel.common.CommonResult;
import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.web3j.crypto.Hash;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.SignedRawTransaction;
import org.web3j.crypto.TransactionDecoder;
import org.web3j.utils.Convert;
import org.web3j.utils.Numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内置轻量级本地 EVM JSON-RPC 模拟节点（/mock-evm-rpc）：
 * 支持真实的 RLP 签名交易解码与 ECDSA 发送方地址恢复（eth_sendRawTransaction）、区块高度推进、余额账本与水龙头充值模拟，
 * 便于在无外部全节点环境下直接验证「扫链 -> 充值入账钩子 -> 提现拉取 -> 冷钱包离线签名 -> 广播上链 -> 归集」完整闭环。
 */
@RestController
@RequestMapping("/mock-evm-rpc")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "cold.sandbox.enabled", havingValue = "true", matchIfMissing = true)
@Slf4j
public class MockEvmRpcController {

    private static final BigInteger DEFAULT_GAS_PRICE = BigInteger.valueOf(1_000_000_000L); // 1 Gwei
    private static final BigInteger SANDBOX_HOT_GENESIS = Convert.toWei("100", Convert.Unit.ETHER).toBigInteger();

    @org.springframework.beans.factory.annotation.Autowired
    private com.dhlyf.walletcold.security.ColdKeyVault coldKeyVault;

    @Value("${mock.evm.hot-wallet-address:}")
    private String initialHotWallet;

    private final AtomicLong blockHeight = new AtomicLong(100L);
    private final Map<Long, List<SimTx>> blockTxs = new ConcurrentHashMap<>();
    private final Map<String, SimTx> txByHash = new ConcurrentHashMap<>();
    private final Map<String, BigInteger> weiBalances = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> nonces = new ConcurrentHashMap<>();

    @PostConstruct
    public void initGenesis() {
        if (initialHotWallet != null && !initialHotWallet.isBlank()) {
            weiBalances.put(initialHotWallet.toLowerCase(), SANDBOX_HOT_GENESIS);
        }
        syncVaultHotWalletGenesis();
    }

    private void syncVaultHotWalletGenesis() {
        String vaultEthHot = coldKeyVault.getHotWalletAddress(com.dhlyf.walletmodel.common.Chain.ETH);
        if (vaultEthHot != null && !vaultEthHot.isBlank()) {
            weiBalances.putIfAbsent(vaultEthHot.toLowerCase(), SANDBOX_HOT_GENESIS);
        }
    }

    @PostMapping
    public JSONObject handleJsonRpc(@RequestBody JSONObject req) throws Exception {
        syncVaultHotWalletGenesis();
        String method = req.getString("method");
        Object id = req.get("id");
        JSONArray params = req.getJSONArray("params");

        Object result = switch (method) {
            case "eth_blockNumber" -> Numeric.encodeQuantity(BigInteger.valueOf(blockHeight.get()));
            case "eth_gasPrice" -> Numeric.encodeQuantity(DEFAULT_GAS_PRICE);
            case "eth_getBalance" -> {
                String addr = params.getString(0).toLowerCase();
                BigInteger bal = weiBalances.getOrDefault(addr, BigInteger.ZERO);
                yield Numeric.encodeQuantity(bal);
            }
            case "eth_getTransactionCount" -> {
                String addr = params.getString(0).toLowerCase();
                long n = nonces.computeIfAbsent(addr, k -> new AtomicLong(0L)).get();
                yield Numeric.encodeQuantity(BigInteger.valueOf(n));
            }
            case "eth_getBlockByNumber" -> buildBlockJson(params.getString(0), params.getBooleanValue(1));
            case "eth_getTransactionByHash" -> {
                SimTx tx = txByHash.get(params.getString(0).toLowerCase());
                yield tx != null ? tx.toTxJson() : null;
            }
            case "eth_getTransactionReceipt" -> {
                SimTx tx = txByHash.get(params.getString(0).toLowerCase());
                yield tx != null ? tx.toReceiptJson() : null;
            }
            case "eth_sendRawTransaction" -> processSignedRawTransaction(params.getString(0));
            case "eth_call" -> "0x0000000000000000000000000000000000000000000000000000000000000000";
            default -> null;
        };

        JSONObject resp = new JSONObject();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("result", result);
        return resp;
    }

    /**
     * 水龙头接口：模拟外部用户在链上向指定充值地址转入 ETH（自动打包新区块）
     */
    @PostMapping("/faucet")
    public CommonResult<Map<String, Object>> simulateExternalDeposit(@RequestBody FaucetReq req) {
        String from = (req.getFromAddress() == null || req.getFromAddress().isBlank())
                ? "0x70997970C51812dc3A010C7d01b50e0d17dc79C8"
                : req.getFromAddress().trim();
        String to = req.getToAddress().trim();
        BigInteger valueWei = Convert.toWei(req.getAmount().toPlainString(), Convert.Unit.ETHER).toBigInteger();

        long newBlock = blockHeight.incrementAndGet();
        long nonce = nonces.computeIfAbsent(from.toLowerCase(), k -> new AtomicLong(0L)).getAndIncrement();
        String txHash = Hash.sha3String(from + ":" + to + ":" + valueWei + ":" + newBlock + ":" + System.nanoTime());

        weiBalances.merge(to.toLowerCase(), valueWei, BigInteger::add);

        SimTx tx = new SimTx();
        tx.setHash(txHash);
        tx.setBlockNumber(newBlock);
        tx.setFrom(from);
        tx.setTo(to);
        tx.setValue(valueWei);
        tx.setNonce(nonce);
        tx.setGasPrice(DEFAULT_GAS_PRICE);
        tx.setGasLimit(BigInteger.valueOf(21000));
        tx.setInput("0x");

        txByHash.put(txHash.toLowerCase(), tx);
        blockTxs.computeIfAbsent(newBlock, k -> new ArrayList<>()).add(tx);

        log.info("[MOCK_EVM_CHAIN] 模拟链上充值已出块 block={}, txHash={}, to={}, amount={} ETH",
                newBlock, txHash, to, req.getAmount());

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("blockNumber", newBlock);
        info.put("txHash", txHash);
        info.put("toAddress", to);
        info.put("amount", req.getAmount());
        return CommonResult.success(info);
    }

    private String processSignedRawTransaction(String rawHex) throws Exception {
        RawTransaction decoded = TransactionDecoder.decode(rawHex);
        if (!(decoded instanceof SignedRawTransaction signedTx)) {
            throw new IllegalArgumentException("Raw transaction is not signed");
        }
        // 真实校验并从 ECDSA 签名恢复出发送方地址！
        String from = signedTx.getFrom();
        String to = signedTx.getTo();
        BigInteger value = signedTx.getValue() == null ? BigInteger.ZERO : signedTx.getValue();
        BigInteger gasPrice = signedTx.getGasPrice() == null ? DEFAULT_GAS_PRICE : signedTx.getGasPrice();
        BigInteger gasLimit = signedTx.getGasLimit() == null ? BigInteger.valueOf(21000) : signedTx.getGasLimit();
        BigInteger gasCost = gasPrice.multiply(BigInteger.valueOf(21000));

        BigInteger senderBal = weiBalances.getOrDefault(from.toLowerCase(), BigInteger.ZERO);
        if (senderBal.compareTo(value.add(gasCost)) < 0) {
            throw new IllegalStateException("Insufficient funds for gas * price + value on " + from);
        }

        weiBalances.put(from.toLowerCase(), senderBal.subtract(value).subtract(gasCost));
        if (to != null) {
            weiBalances.merge(to.toLowerCase(), value, BigInteger::add);
        }
        nonces.computeIfAbsent(from.toLowerCase(), k -> new AtomicLong(0L)).incrementAndGet();

        long newBlock = blockHeight.incrementAndGet();
        String txHash = Hash.sha3(rawHex);

        SimTx tx = new SimTx();
        tx.setHash(txHash);
        tx.setBlockNumber(newBlock);
        tx.setFrom(from);
        tx.setTo(to);
        tx.setValue(value);
        tx.setNonce(signedTx.getNonce().longValue());
        tx.setGasPrice(gasPrice);
        tx.setGasLimit(gasLimit);
        String data = signedTx.getData();
        tx.setInput((data == null || data.isEmpty()) ? "0x" : (data.startsWith("0x") ? data : "0x" + data));

        txByHash.put(txHash.toLowerCase(), tx);
        blockTxs.computeIfAbsent(newBlock, k -> new ArrayList<>()).add(tx);

        log.info("[MOCK_EVM_CHAIN] 已验签并打包冷钱包签名交易 block={}, txHash={}, from={}, to={}, valueWei={}",
                newBlock, txHash, from, to, value);
        return txHash;
    }

    private JSONObject buildBlockJson(String blockParam, boolean fullTx) {
        long num = "latest".equalsIgnoreCase(blockParam)
                ? blockHeight.get()
                : Numeric.decodeQuantity(blockParam).longValue();
        JSONObject block = new JSONObject();
        block.put("number", Numeric.encodeQuantity(BigInteger.valueOf(num)));
        block.put("hash", Hash.sha3String("block:" + num));
        block.put("parentHash", Hash.sha3String("block:" + (num - 1)));
        block.put("timestamp", Numeric.encodeQuantity(BigInteger.valueOf(System.currentTimeMillis() / 1000)));
        List<SimTx> txs = blockTxs.getOrDefault(num, List.of());
        JSONArray arr = new JSONArray();
        for (SimTx tx : txs) {
            arr.add(fullTx ? tx.toTxJson() : tx.getHash());
        }
        block.put("transactions", arr);
        return block;
    }

    @Data
    public static class FaucetReq {
        private String fromAddress;
        private String toAddress;
        private BigDecimal amount = BigDecimal.ONE;
    }

    @Data
    public static class SimTx {
        private String hash;
        private long blockNumber;
        private String from;
        private String to;
        private BigInteger value;
        private long nonce;
        private BigInteger gasPrice;
        private BigInteger gasLimit;
        private String input;

        public JSONObject toTxJson() {
            JSONObject j = new JSONObject();
            j.put("hash", hash);
            j.put("nonce", Numeric.encodeQuantity(BigInteger.valueOf(nonce)));
            j.put("blockHash", Hash.sha3String("block:" + blockNumber));
            j.put("blockNumber", Numeric.encodeQuantity(BigInteger.valueOf(blockNumber)));
            j.put("transactionIndex", "0x0");
            j.put("from", from);
            j.put("to", to);
            j.put("value", Numeric.encodeQuantity(value));
            j.put("gasPrice", Numeric.encodeQuantity(gasPrice));
            j.put("gas", Numeric.encodeQuantity(gasLimit));
            j.put("input", input);
            return j;
        }

        public JSONObject toReceiptJson() {
            JSONObject j = new JSONObject();
            j.put("transactionHash", hash);
            j.put("transactionIndex", "0x0");
            j.put("blockHash", Hash.sha3String("block:" + blockNumber));
            j.put("blockNumber", Numeric.encodeQuantity(BigInteger.valueOf(blockNumber)));
            j.put("from", from);
            j.put("to", to);
            j.put("cumulativeGasUsed", Numeric.encodeQuantity(BigInteger.valueOf(21000)));
            j.put("gasUsed", Numeric.encodeQuantity(BigInteger.valueOf(21000)));
            j.put("status", "0x1");
            JSONArray logs = new JSONArray();
            if (input != null && input.length() >= 138 && input.startsWith("0xa9059cbb") && to != null && from != null) {
                JSONObject logObj = new JSONObject();
                logObj.put("removed", false);
                logObj.put("logIndex", "0x0");
                logObj.put("transactionIndex", "0x0");
                logObj.put("transactionHash", hash);
                logObj.put("blockHash", Hash.sha3String("block:" + blockNumber));
                logObj.put("blockNumber", Numeric.encodeQuantity(BigInteger.valueOf(blockNumber)));
                logObj.put("address", to);
                String cleanFrom = Numeric.cleanHexPrefix(from).toLowerCase();
                String topicFrom = "0x" + "0".repeat(Math.max(0, 64 - cleanFrom.length())) + cleanFrom;
                String topicTo = "0x" + input.substring(10, 74).toLowerCase();
                String dataHex = "0x" + input.substring(74, 138).toLowerCase();
                logObj.put("topics", List.of(
                        "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef",
                        topicFrom,
                        topicTo
                ));
                logObj.put("data", dataHex);
                logs.add(logObj);
            }
            j.put("logs", logs);
            return j;
        }
    }
}
