package com.dhlyf.walletsui.service;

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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Sui Network (原生 SUI 与 Move Coin) 公链服务实现
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SuiChainServiceImpl implements ChainService {

    public static final String NATIVE_SUI_COIN_TYPE = "0x2::sui::SUI";
    private static final BigDecimal MIST_PER_SUI = new BigDecimal("1000000000");
    private static final BigDecimal DEFAULT_SUI_GAS = new BigDecimal("0.005");

    private final ContractService contractService;
    private final FeeTransferService feeTransferService;

    @Value("${sui.rpcAddress}")
    private String rpcAddress;

    @Value("${sui.hotWalletAddress}")
    private String hotWalletAddress;

    @Value("${sui.hotWalletPrivateKey}")
    private String hotWalletPrivateKey;

    @Value("${coolwallet.url}")
    private String coolWalletUrl;

    @Override
    public Long getNowBlockNumber() {
        try {
            JSONObject resp = rpcCall("sui_getLatestCheckpointSequenceNumber", new JSONArray());
            return Long.parseLong(resp.getString("result"));
        } catch (Exception e) {
            log.error("[SUI] 获取最新 Checkpoint 高度失败: {}", e.getMessage());
            return 0L;
        }
    }

    public JSONArray getCheckpointTransactionBlocks(long checkpointSeq) {
        JSONArray cpParams = new JSONArray(List.of(String.valueOf(checkpointSeq)));
        JSONObject cpResp = rpcCall("sui_getCheckpoint", cpParams);
        JSONObject cpResult = cpResp.getJSONObject("result");
        if (cpResult == null) {
            return new JSONArray();
        }
        JSONArray digests = cpResult.getJSONArray("transactions");
        if (digests == null || digests.isEmpty()) {
            return new JSONArray();
        }
        JSONArray multiParams = new JSONArray(List.of(
                digests,
                Map.of(
                        "showBalanceChanges", true,
                        "showEffects", true,
                        "showInput", true
                )
        ));
        JSONObject txResp = rpcCall("sui_multiGetTransactionBlocks", multiParams);
        JSONArray result = txResp.getJSONArray("result");
        return result != null ? result : new JSONArray();
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return transfer(address, amount, hotWalletAddress, hotWalletPrivateKey);
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        try {
            long mistAmount = amount.multiply(MIST_PER_SUI).longValue();
            List<String> inputCoins = listCoinObjectIds(fromAddress, NATIVE_SUI_COIN_TYPE);
            JSONArray params = new JSONArray(List.of(
                    fromAddress,
                    inputCoins,
                    List.of(address),
                    List.of(String.valueOf(mistAmount)),
                    "5000000"
            ));
            JSONObject buildResp = rpcCall("unsafe_paySui", params);
            String txBytes = extractTxBytes(buildResp);
            String sigBase64 = coolSign(txBytes, fromPrivateKey);
            return executeSignedTx(txBytes, sigBase64);
        } catch (Exception e) {
            log.error("[SUI] 原生 SUI 转账失败 to={}, amount={}", address, amount, e);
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
            List<String> tokenObjects = listCoinObjectIds(fromAddress, contract);
            JSONArray params = new JSONArray();
            params.add(fromAddress);
            params.add(tokenObjects);
            params.add(List.of(address));
            params.add(List.of(String.valueOf(rawUnits)));
            params.add(null);
            params.add("5000000");

            JSONObject buildResp = rpcCall("unsafe_pay", params);
            String txBytes = extractTxBytes(buildResp);
            String sigBase64 = coolSign(txBytes, fromPrivateKey);
            return executeSignedTx(txBytes, sigBase64);
        } catch (Exception e) {
            log.error("[SUI] Move Coin 转账失败 coinType={}, to={}, amount={}", contract, address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public BigDecimal getGas() {
        return DEFAULT_SUI_GAS;
    }

    @Override
    public BigDecimal getBalance(String address) {
        return queryCoinBalance(address, NATIVE_SUI_COIN_TYPE, 9);
    }

    @Override
    public BigDecimal getTokenBalance(String address, String coinType) {
        Coin coin = contractService.getByAddress(coinType);
        int decimals = (coin != null && coin.getCoinDecimals() != null) ? coin.getCoinDecimals() : 6;
        return queryCoinBalance(address, coinType, decimals);
    }

    @Override
    public String getHotWalletAddress() {
        return hotWalletAddress;
    }

    @Override
    public BigDecimal processCollectGas(Coin coin, Account account) {
        BigDecimal fee = getGas();
        BigDecimal balance = getBalance(account.getAddress());
        if (balance.compareTo(fee) < 0) {
            if (CoinType.token.name().equals(coin.getType())) {
                String digest = transfer(account.getAddress(), fee);
                FeeTransfer ft = new FeeTransfer();
                ft.setAccountId(account.getId());
                ft.setFromAddress(hotWalletAddress);
                ft.setToAddress(account.getAddress());
                ft.setAmount(fee);
                ft.setTxid(digest);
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
        return Chain.SUI.name();
    }

    private BigDecimal queryCoinBalance(String address, String coinType, int decimals) {
        try {
            JSONArray params = new JSONArray(List.of(address, coinType));
            JSONObject resp = rpcCall("suix_getBalance", params);
            JSONObject result = resp.getJSONObject("result");
            if (result == null || result.getString("totalBalance") == null) {
                return BigDecimal.ZERO;
            }
            return new BigDecimal(result.getString("totalBalance"))
                    .divide(BigDecimal.TEN.pow(decimals), decimals, RoundingMode.DOWN);
        } catch (Exception e) {
            log.error("[SUI] 查询余额失败 address={}, coinType={}", address, coinType, e);
            return BigDecimal.ZERO;
        }
    }

    private List<String> listCoinObjectIds(String owner, String coinType) {
        JSONArray params = new JSONArray();
        params.add(owner);
        params.add(coinType);
        params.add(null);
        params.add(20);
        JSONObject resp = rpcCall("suix_getCoins", params);
        JSONObject res = resp.getJSONObject("result");
        if (res == null || res.getJSONArray("data") == null) {
            return Collections.emptyList();
        }
        JSONArray arr = res.getJSONArray("data");
        List<String> ids = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            ids.add(arr.getJSONObject(i).getString("coinObjectId"));
        }
        return ids;
    }

    private String extractTxBytes(JSONObject buildResp) {
        JSONObject res = buildResp.getJSONObject("result");
        if (res == null || res.getString("txBytes") == null) {
            throw new IllegalStateException("Sui transaction build failed: " + buildResp);
        }
        return res.getString("txBytes");
    }

    private String coolSign(String txBytesBase64, String privateKey) {
        MultiChainSignRaws.SuiRaw raw = MultiChainSignRaws.SuiRaw.builder()
                .txBytesBase64(txBytesBase64)
                .privateKey(privateKey)
                .build();
        RequestData<?> req = CoolWalletFormatParam.formatParma(raw, Chain.SUI);
        String body = HttpUtil.createPost(coolWalletUrl + "/sign/sui")
                .header("Content-Type", "application/json")
                .body(JSONObject.toJSONString(req))
                .execute().body();
        CommonResult<?> result = JSONObject.parseObject(body, CommonResult.class);
        if (result != null && Integer.valueOf(0).equals(result.getCode())) {
            return (String) result.getData();
        }
        throw new IllegalStateException("Cold wallet Sui sign failed: " + body);
    }

    private String executeSignedTx(String txBytesBase64, String sigBase64) {
        JSONArray params = new JSONArray(List.of(
                txBytesBase64,
                List.of(sigBase64),
                Map.of("showEffects", true),
                "WaitForLocalExecution"
        ));
        JSONObject resp = rpcCall("sui_executeTransactionBlock", params);
        JSONObject res = resp.getJSONObject("result");
        if (res == null || res.getString("digest") == null) {
            throw new IllegalStateException("Sui executeTransactionBlock failed: " + resp);
        }
        return res.getString("digest");
    }

    private JSONObject rpcCall(String method, JSONArray params) {
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", 1);
        req.put("method", method);
        req.put("params", params);
        String respStr = HttpUtil.createPost(rpcAddress)
                .header("Content-Type", "application/json")
                .timeout(15000)
                .body(req.toJSONString())
                .execute().body();
        return JSONObject.parseObject(respStr);
    }
}
