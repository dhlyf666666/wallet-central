package com.dhlyf.walletdoge.service;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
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
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dogecoin (DOGE UTXO) 公链服务实现
 */
@Service
@Slf4j
public class DogeChainServiceImpl implements ChainService {

    private static final BigDecimal KOINU_PER_DOGE = new BigDecimal("100000000");
    private static final BigDecimal DEFAULT_DOGE_FEE = new BigDecimal("0.01");

    @Value("${doge.rpcAddress}")
    private String rpcAddress;

    @Value("${doge.rpcUser:}")
    private String rpcUser;

    @Value("${doge.rpcPassword:}")
    private String rpcPassword;

    @Value("${doge.hotWalletAddress}")
    private String hotWalletAddress;

    @Value("${doge.hotWalletPrivateKey}")
    private String hotWalletPrivateKey;

    @Value("${coolwallet.url}")
    private String coolWalletUrl;

    @Override
    public Long getNowBlockNumber() {
        try {
            JSONObject resp = rpcCall("getblockcount", new JSONArray());
            return resp.getLongValue("result");
        } catch (Exception e) {
            log.error("[DOGE] 获取最新区块高度失败: {}", e.getMessage());
            return 0L;
        }
    }

    public JSONArray getBlockTransactions(long height) {
        JSONObject hashResp = rpcCall("getblockhash", new JSONArray(List.of(height)));
        String blockHash = hashResp.getString("result");
        if (!StringUtils.hasText(blockHash)) {
            return new JSONArray();
        }
        JSONObject blockResp = rpcCall("getblock", new JSONArray(List.of(blockHash, 2)));
        JSONObject res = blockResp.getJSONObject("result");
        JSONArray txs = res != null ? res.getJSONArray("tx") : null;
        return txs != null ? txs : new JSONArray();
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return transfer(address, amount, hotWalletAddress, hotWalletPrivateKey);
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        try {
            BigDecimal fee = getGas();
            JSONArray utxos = listUnspent(fromAddress);
            JSONArray inputs = new JSONArray();
            BigDecimal accumulated = BigDecimal.ZERO;
            BigDecimal required = amount.add(fee);

            for (int i = 0; i < utxos.size(); i++) {
                JSONObject u = utxos.getJSONObject(i);
                JSONObject in = new JSONObject();
                in.put("txid", u.getString("txid"));
                in.put("vout", u.getIntValue("vout"));
                inputs.add(in);
                accumulated = accumulated.add(u.getBigDecimal("amount"));
                if (accumulated.compareTo(required) >= 0) {
                    break;
                }
            }
            if (accumulated.compareTo(required) < 0) {
                throw new IllegalStateException("Insufficient DOGE UTXO balance: have " + accumulated + ", need " + required);
            }

            Map<String, BigDecimal> outputs = new LinkedHashMap<>();
            outputs.put(address, amount.setScale(8, RoundingMode.DOWN));
            BigDecimal change = accumulated.subtract(required).setScale(8, RoundingMode.DOWN);
            if (change.compareTo(new BigDecimal("0.01")) >= 0) {
                outputs.put(fromAddress, outputs.getOrDefault(fromAddress, BigDecimal.ZERO).add(change));
            }

            JSONObject rawResp = rpcCall("createrawtransaction", new JSONArray(List.of(inputs, outputs)));
            String unsignedHex = rawResp.getString("result");

            MultiChainSignRaws.UtxoRaw signReq = MultiChainSignRaws.UtxoRaw.builder()
                    .chain(Chain.DOGE.name())
                    .fromAddress(fromAddress)
                    .toAddress(address)
                    .amountSat(amount.multiply(KOINU_PER_DOGE).longValue())
                    .feeSat(fee.multiply(KOINU_PER_DOGE).longValue())
                    .utxosJson(utxos.toJSONString())
                    .unsignedRawHex(unsignedHex)
                    .privateKey(fromPrivateKey)
                    .build();

            String signedHex = coolSign(signReq);
            JSONObject sendResp = rpcCall("sendrawtransaction", new JSONArray(List.of(signedHex)));
            if (sendResp.get("error") != null) {
                throw new IllegalStateException("DOGE sendrawtransaction error: " + sendResp.getString("error"));
            }
            return sendResp.getString("result");
        } catch (Exception e) {
            log.error("[DOGE] DOGE 转账失败 to={}, amount={}", address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public BigDecimal getGas() {
        return DEFAULT_DOGE_FEE;
    }

    @Override
    public BigDecimal getBalance(String address) {
        try {
            JSONArray utxos = listUnspent(address);
            BigDecimal sum = BigDecimal.ZERO;
            for (int i = 0; i < utxos.size(); i++) {
                BigDecimal val = utxos.getJSONObject(i).getBigDecimal("amount");
                if (val != null) {
                    sum = sum.add(val);
                }
            }
            return sum;
        } catch (Exception e) {
            log.error("[DOGE] 查询 UTXO 余额失败 address={}", address, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public String getHotWalletAddress() {
        return hotWalletAddress;
    }

    @Override
    public String getChain() {
        return Chain.DOGE.name();
    }

    private JSONArray listUnspent(String address) {
        JSONArray params = new JSONArray(List.of(1, 9999999, List.of(address)));
        JSONObject resp = rpcCall("listunspent", params);
        JSONArray arr = resp.getJSONArray("result");
        return arr != null ? arr : new JSONArray();
    }

    private String coolSign(MultiChainSignRaws.UtxoRaw raw) {
        RequestData<?> req = CoolWalletFormatParam.formatParma(raw, Chain.DOGE);
        String body = HttpUtil.createPost(coolWalletUrl + "/sign/doge")
                .header("Content-Type", "application/json")
                .body(JSONObject.toJSONString(req))
                .execute().body();
        CommonResult<?> result = JSONObject.parseObject(body, CommonResult.class);
        if (result != null && Integer.valueOf(0).equals(result.getCode())) {
            return (String) result.getData();
        }
        throw new IllegalStateException("Cold wallet DOGE sign failed: " + body);
    }

    private JSONObject rpcCall(String method, JSONArray params) {
        JSONObject reqBody = new JSONObject();
        reqBody.put("jsonrpc", "1.0");
        reqBody.put("id", "wallet-doge");
        reqBody.put("method", method);
        reqBody.put("params", params);
        HttpRequest req = HttpUtil.createPost(rpcAddress)
                .header("Content-Type", "application/json")
                .timeout(15000)
                .body(reqBody.toJSONString());
        if (StringUtils.hasText(rpcUser)) {
            req.basicAuth(rpcUser, rpcPassword);
        }
        return JSONObject.parseObject(req.execute().body());
    }
}
