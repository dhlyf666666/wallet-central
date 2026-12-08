package com.dhlyf.walletapt.service;

import cn.hutool.core.net.URLEncodeUtil;
import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.Account;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletdao.mybatis.orm.FeeTransfer;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CoinType;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.common.WalletException;
import com.dhlyf.walletmodel.common.WalletResult;
import com.dhlyf.walletmodel.web.req.RequestData;
import com.dhlyf.walletmodel.web.req.cool.CoolWalletFormatParam;
import com.dhlyf.walletmodel.web.req.cool.MultiChainSignRaws;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletservice.service.FeeTransferService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

/**
 * Aptos (Move L1 原生 APT 与 Move Coin) 公链服务实现
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AptChainServiceImpl implements ChainService {

    public static final String NATIVE_APT_COIN = "0x1::aptos_coin::AptosCoin";
    private static final BigDecimal OCTAS_PER_APT = new BigDecimal("100000000");
    private static final BigDecimal DEFAULT_APT_GAS = new BigDecimal("0.002");

    private final ContractService contractService;
    private final FeeTransferService feeTransferService;

    @Value("${apt.rpcAddress}")
    private String rpcAddress;

    @Value("${apt.hotWalletAddress}")
    private String hotWalletAddress;

    @Value("${apt.hotWalletPrivateKey}")
    private String hotWalletPrivateKey;

    @Value("${coolwallet.url}")
    private String coolWalletUrl;

    @Override
    public Long getNowBlockNumber() {
        try {
            String body = HttpUtil.createGet(cleanBaseUrl() + "/").timeout(15000).execute().body();
            JSONObject ledger = JSONObject.parseObject(body);
            return Long.parseLong(ledger.getString("block_height"));
        } catch (Exception e) {
            log.error("[APT] 获取最新区块高度失败: {}", e.getMessage());
            return 0L;
        }
    }

    public JSONArray getBlockTransactions(long blockHeight) {
        String url = cleanBaseUrl() + "/blocks/by_height/" + blockHeight + "?with_transactions=true";
        String body = HttpUtil.createGet(url).timeout(15000).execute().body();
        JSONObject block = JSONObject.parseObject(body);
        JSONArray txs = block != null ? block.getJSONArray("transactions") : null;
        return txs != null ? txs : new JSONArray();
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return transfer(address, amount, hotWalletAddress, hotWalletPrivateKey);
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        try {
            long octas = amount.multiply(OCTAS_PER_APT).longValue();
            JSONObject payload = new JSONObject();
            payload.put("type", "entry_function_payload");
            payload.put("function", "0x1::aptos_account::transfer");
            payload.put("type_arguments", Collections.emptyList());
            payload.put("arguments", List.of(address, String.valueOf(octas)));
            return submitEntryTransaction(fromAddress, fromPrivateKey, payload);
        } catch (Exception e) {
            log.error("[APT] 原生 APT 转账失败 to={}, amount={}", address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public String transferToken(String contract, Integer coinDecimals, String address, BigDecimal amount) {
        return transferToken(contract, coinDecimals, address, amount, hotWalletAddress, hotWalletPrivateKey);
    }

    @Override
    public String transferToken(String contract, Integer coinDecimals, String address, BigDecimal amount,
                                String fromAddress, String fromPrivateKey) {
        try {
            int decimals = coinDecimals != null ? coinDecimals : 6;
            long rawUnits = amount.multiply(BigDecimal.TEN.pow(decimals)).longValue();
            JSONObject payload = new JSONObject();
            payload.put("type", "entry_function_payload");
            payload.put("function", "0x1::aptos_account::transfer_coins");
            payload.put("type_arguments", List.of(contract));
            payload.put("arguments", List.of(address, String.valueOf(rawUnits)));
            return submitEntryTransaction(fromAddress, fromPrivateKey, payload);
        } catch (Exception e) {
            log.error("[APT] Move Coin 转账失败 coinType={}, to={}, amount={}", contract, address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public BigDecimal getGas() {
        return DEFAULT_APT_GAS;
    }

    @Override
    public BigDecimal getBalance(String address) {
        return queryMoveCoinBalance(address, NATIVE_APT_COIN, 8);
    }

    @Override
    public BigDecimal getTokenBalance(String address, String coinType) {
        Coin coin = contractService.getByAddress(coinType);
        int decimals = (coin != null && coin.getCoinDecimals() != null) ? coin.getCoinDecimals() : 6;
        return queryMoveCoinBalance(address, coinType, decimals);
    }

    @Override
    public String getHotWalletAddress() {
        return hotWalletAddress;
    }

    @Override
    public BigDecimal processCollectGas(Coin coin, Account account) {
        BigDecimal fee = getGas();
        BigDecimal aptBalance = getBalance(account.getAddress());
        if (aptBalance.compareTo(fee) < 0) {
            if (CoinType.token.name().equals(coin.getType())) {
                String txHash = transfer(account.getAddress(), fee);
                FeeTransfer ft = new FeeTransfer();
                ft.setAccountId(account.getId());
                ft.setFromAddress(hotWalletAddress);
                ft.setToAddress(account.getAddress());
                ft.setAmount(fee);
                ft.setTxid(txHash);
                ft.setStatus(1);
                ft.setChainType(getChain());
                feeTransferService.save(ft);
            }
            return null;
        }
        return fee;
    }

    @Override
    public String getChain() {
        return Chain.APT.name();
    }

    private BigDecimal queryMoveCoinBalance(String address, String coinType, int decimals) {
        try {
            String url = cleanBaseUrl() + "/accounts/" + address + "/balance/" + URLEncodeUtil.encode(coinType);
            String body = HttpUtil.createGet(url).timeout(10000).execute().body();
            String cleaned = body != null ? body.replace("\"", "").trim() : "0";
            if (cleaned.startsWith("{")) {
                return BigDecimal.ZERO;
            }
            return new BigDecimal(cleaned).divide(BigDecimal.TEN.pow(decimals), decimals, RoundingMode.DOWN);
        } catch (Exception e) {
            log.error("[APT] 查询余额失败 address={}, coinType={}", address, coinType, e);
            return BigDecimal.ZERO;
        }
    }

    private String submitEntryTransaction(String fromAddress, String fromPrivateKey, JSONObject payload) {
        String acctBody = HttpUtil.createGet(cleanBaseUrl() + "/accounts/" + fromAddress).timeout(10000).execute().body();
        JSONObject acct = JSONObject.parseObject(acctBody);
        String seqNum = acct != null && acct.getString("sequence_number") != null
                ? acct.getString("sequence_number") : "0";

        JSONObject txReq = new JSONObject();
        txReq.put("sender", fromAddress);
        txReq.put("sequence_number", seqNum);
        txReq.put("max_gas_amount", "2000");
        txReq.put("gas_unit_price", "100");
        txReq.put("expiration_timestamp_secs", String.valueOf(Instant.now().getEpochSecond() + 600));
        txReq.put("payload", payload);

        String encodedMsg = HttpUtil.createPost(cleanBaseUrl() + "/transactions/encode_submission")
                .header("Content-Type", "application/json")
                .body(txReq.toJSONString())
                .execute().body();
        String signingHex = encodedMsg != null ? encodedMsg.replace("\"", "").trim() : "";
        if (!signingHex.startsWith("0x")) {
            throw new IllegalStateException("Aptos encode_submission error: " + encodedMsg);
        }

        JSONObject sigJson = JSONObject.parseObject(coolSign(signingHex, fromPrivateKey));
        txReq.put("signature", sigJson);

        String submitRespStr = HttpUtil.createPost(cleanBaseUrl() + "/transactions")
                .header("Content-Type", "application/json")
                .body(txReq.toJSONString())
                .execute().body();
        JSONObject submitResp = JSONObject.parseObject(submitRespStr);
        if (submitResp == null || submitResp.getString("hash") == null) {
            throw new IllegalStateException("Aptos transaction submit failed: " + submitRespStr);
        }
        return submitResp.getString("hash");
    }

    private String coolSign(String signingMessageHex, String privateKey) {
        MultiChainSignRaws.AptRaw raw = MultiChainSignRaws.AptRaw.builder()
                .signingMessageHex(signingMessageHex)
                .privateKey(privateKey)
                .build();
        RequestData<?> req = CoolWalletFormatParam.formatParma(raw, Chain.APT);
        String body = HttpUtil.createPost(coolWalletUrl + "/sign/apt")
                .header("Content-Type", "application/json")
                .body(JSONObject.toJSONString(req))
                .execute().body();
        CommonResult<?> result = JSONObject.parseObject(body, CommonResult.class);
        if (result != null && Integer.valueOf(0).equals(result.getCode())) {
            return (String) result.getData();
        }
        throw new IllegalStateException("Cold wallet Aptos sign failed: " + body);
    }

    private String cleanBaseUrl() {
        return rpcAddress.endsWith("/") ? rpcAddress.substring(0, rpcAddress.length() - 1) : rpcAddress;
    }
}
