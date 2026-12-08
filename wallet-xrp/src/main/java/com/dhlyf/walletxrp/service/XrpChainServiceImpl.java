package com.dhlyf.walletxrp.service;

import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.Account;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.common.WalletException;
import com.dhlyf.walletmodel.common.WalletResult;
import com.dhlyf.walletmodel.web.req.RequestData;
import com.dhlyf.walletmodel.web.req.cool.CoolWalletFormatParam;
import com.dhlyf.walletmodel.web.req.cool.MultiChainSignRaws;
import com.dhlyf.walletservice.service.ChainService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * XRP Ledger (XRPL Rippled JSON-RPC) 公链服务实现
 */
@Service
@Slf4j
public class XrpChainServiceImpl implements ChainService {

    private static final BigDecimal DROPS_PER_XRP = new BigDecimal("1000000");
    private static final long DEFAULT_FEE_DROPS = 12L;
    /** XRPL 账户基础保留金 (1 XRP Reserve) */
    private static final BigDecimal ACCOUNT_RESERVE_XRP = new BigDecimal("1.000012");

    @Value("${xrp.rpcAddress}")
    private String rpcAddress;

    @Value("${xrp.hotWalletAddress}")
    private String hotWalletAddress;

    @Value("${xrp.hotWalletPrivateKey}")
    private String hotWalletPrivateKey;

    @Value("${coolwallet.url}")
    private String coolWalletUrl;

    @Override
    public Long getNowBlockNumber() {
        try {
            JSONObject resp = rpcCall("ledger_closed", new JSONArray(List.of(Map.of())));
            JSONObject res = resp.getJSONObject("result");
            return res != null ? res.getLongValue("ledger_index") : 0L;
        } catch (Exception e) {
            log.error("[XRP] 获取已确认 Ledger 高度失败: {}", e.getMessage());
            return 0L;
        }
    }

    public JSONArray getLedgerTransactions(long ledgerIndex) {
        JSONArray params = new JSONArray(List.of(Map.of(
                "ledger_index", ledgerIndex,
                "transactions", true,
                "expand", true
        )));
        JSONObject resp = rpcCall("ledger", params);
        JSONObject res = resp.getJSONObject("result");
        if (res == null || res.getJSONObject("ledger") == null) {
            return new JSONArray();
        }
        JSONArray txs = res.getJSONObject("ledger").getJSONArray("transactions");
        return txs != null ? txs : new JSONArray();
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return transfer(address, amount, hotWalletAddress, hotWalletPrivateKey);
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        try {
            long drops = amount.multiply(DROPS_PER_XRP).longValue();
            long seq = fetchAccountSequence(fromAddress);
            long latestLedger = getNowBlockNumber();

            MultiChainSignRaws.XrpRaw raw = MultiChainSignRaws.XrpRaw.builder()
                    .fromAddress(fromAddress)
                    .toAddress(address)
                    .amountDrops(drops)
                    .feeDrops(DEFAULT_FEE_DROPS)
                    .sequence(seq)
                    .lastLedgerSequence(latestLedger + 20)
                    .privateKey(fromPrivateKey)
                    .build();

            String txBlobHex = coolSign(raw);
            return submitSignedBlob(txBlobHex);
        } catch (Exception e) {
            log.error("[XRP] XRP 转账失败 to={}, amount={}", address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public BigDecimal getGas() {
        return new BigDecimal(DEFAULT_FEE_DROPS).divide(DROPS_PER_XRP, 6, RoundingMode.UP);
    }

    @Override
    public BigDecimal getBalance(String address) {
        try {
            JSONArray params = new JSONArray(List.of(Map.of(
                    "account", address,
                    "ledger_index", "validated"
            )));
            JSONObject resp = rpcCall("account_info", params);
            JSONObject res = resp.getJSONObject("result");
            if (res == null || res.getJSONObject("account_data") == null) {
                return BigDecimal.ZERO;
            }
            String drops = res.getJSONObject("account_data").getString("Balance");
            return new BigDecimal(drops).divide(DROPS_PER_XRP, 6, RoundingMode.DOWN);
        } catch (Exception e) {
            log.error("[XRP] 查询 XRP 余额失败 address={}", address, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public BigDecimal getTokenBalance(String address, String issuerAndCurrency) {
        try {
            JSONArray params = new JSONArray(List.of(Map.of("account", address)));
            JSONObject resp = rpcCall("account_lines", params);
            JSONObject res = resp.getJSONObject("result");
            if (res == null || res.getJSONArray("lines") == null) {
                return BigDecimal.ZERO;
            }
            JSONArray lines = res.getJSONArray("lines");
            for (int i = 0; i < lines.size(); i++) {
                JSONObject line = lines.getJSONObject(i);
                String key = line.getString("account") + ":" + line.getString("currency");
                if (issuerAndCurrency.equalsIgnoreCase(key) || issuerAndCurrency.equalsIgnoreCase(line.getString("account"))) {
                    return new BigDecimal(line.getString("balance"));
                }
            }
            return BigDecimal.ZERO;
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    @Override
    public String getHotWalletAddress() {
        return hotWalletAddress;
    }

    @Override
    public BigDecimal processCollectGas(Coin coin, Account account) {
        BigDecimal balance = getBalance(account.getAddress());
        if (balance.compareTo(ACCOUNT_RESERVE_XRP) <= 0) {
            return null;
        }
        return ACCOUNT_RESERVE_XRP;
    }

    @Override
    public String getChain() {
        return Chain.XRP.name();
    }

    private long fetchAccountSequence(String address) {
        JSONArray params = new JSONArray(List.of(Map.of(
                "account", address,
                "ledger_index", "current"
        )));
        JSONObject resp = rpcCall("account_info", params);
        JSONObject res = resp.getJSONObject("result");
        if (res != null && res.getJSONObject("account_data") != null) {
            return res.getJSONObject("account_data").getLongValue("Sequence");
        }
        return 1L;
    }

    private String coolSign(MultiChainSignRaws.XrpRaw raw) {
        RequestData<?> req = CoolWalletFormatParam.formatParma(raw, Chain.XRP);
        String body = HttpUtil.createPost(coolWalletUrl + "/sign/xrp")
                .header("Content-Type", "application/json")
                .body(JSONObject.toJSONString(req))
                .execute().body();
        CommonResult<?> result = JSONObject.parseObject(body, CommonResult.class);
        if (result != null && Integer.valueOf(0).equals(result.getCode())) {
            return (String) result.getData();
        }
        throw new IllegalStateException("Cold wallet XRP sign failed: " + body);
    }

    private String submitSignedBlob(String txBlobHex) {
        JSONArray params = new JSONArray(List.of(Map.of("tx_blob", txBlobHex)));
        JSONObject resp = rpcCall("submit", params);
        JSONObject res = resp.getJSONObject("result");
        if (res == null || res.getJSONObject("tx_json") == null) {
            throw new IllegalStateException("XRPL submit failed: " + resp);
        }
        return res.getJSONObject("tx_json").getString("hash");
    }

    private JSONObject rpcCall(String method, JSONArray params) {
        JSONObject req = new JSONObject();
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
