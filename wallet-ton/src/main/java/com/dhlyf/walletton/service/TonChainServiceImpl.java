package com.dhlyf.walletton.service;

import cn.hutool.core.net.URLEncodeUtil;
import cn.hutool.http.HttpRequest;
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
import com.dhlyf.walletservice.service.FeeTransferService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collections;

/**
 * The Open Network (TON Wallet V4R2 与 Jettons) 公链服务实现
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TonChainServiceImpl implements ChainService {

    private static final BigDecimal NANOTON_PER_TON = new BigDecimal("1000000000");
    private static final BigDecimal DEFAULT_TON_GAS = new BigDecimal("0.015");

    private final FeeTransferService feeTransferService;

    @Value("${ton.rpcAddress}")
    private String rpcAddress;

    @Value("${ton.apiKey:}")
    private String apiKey;

    @Value("${ton.hotWalletAddress}")
    private String hotWalletAddress;

    @Value("${ton.hotWalletPrivateKey}")
    private String hotWalletPrivateKey;

    @Value("${coolwallet.url}")
    private String coolWalletUrl;

    @Override
    public Long getNowBlockNumber() {
        try {
            JSONObject resp = getJson("/getMasterchainInfo");
            JSONObject result = resp.getJSONObject("result");
            return result != null && result.getJSONObject("last") != null
                    ? result.getJSONObject("last").getLongValue("seqno") : 0L;
        } catch (Exception e) {
            log.error("[TON] 获取 Masterchain seqno 失败: {}", e.getMessage());
            return 0L;
        }
    }

    public JSONArray getMasterchainShardTransactions(long mcSeqno) {
        JSONArray out = new JSONArray();
        JSONObject shardsResp = getJson("/shards?seqno=" + mcSeqno);
        JSONObject res = shardsResp.getJSONObject("result");
        if (res == null || res.getJSONArray("shards") == null) {
            return out;
        }
        JSONArray shards = res.getJSONArray("shards");
        for (int i = 0; i < shards.size(); i++) {
            JSONObject shardObj = shards.getJSONObject(i);
            int wc = shardObj.getIntValue("workchain");
            String shard = shardObj.getString("shard");
            long seqno = shardObj.getLongValue("seqno");
            JSONObject blockTxs = getJson("/getBlockTransactions?workchain=" + wc
                    + "&shard=" + URLEncodeUtil.encode(shard) + "&seqno=" + seqno);
            JSONObject btRes = blockTxs.getJSONObject("result");
            if (btRes != null && btRes.getJSONArray("transactions") != null) {
                JSONArray txs = btRes.getJSONArray("transactions");
                for (int j = 0; j < txs.size(); j++) {
                    JSONObject item = txs.getJSONObject(j);
                    item.put("mcSeqno", mcSeqno);
                    out.add(item);
                }
            }
        }
        return out;
    }

    public JSONArray fetchAccountTransactionDetail(String account, String lt, String hash) {
        String path = "/getTransactions?address=" + URLEncodeUtil.encode(account)
                + "&limit=1&lt=" + URLEncodeUtil.encode(lt)
                + "&hash=" + URLEncodeUtil.encode(hash);
        JSONObject resp = getJson(path);
        JSONArray arr = resp.getJSONArray("result");
        return arr != null ? arr : new JSONArray();
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return transfer(address, amount, hotWalletAddress, hotWalletPrivateKey);
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        try {
            long nanoAmount = amount.multiply(NANOTON_PER_TON).longValue();
            long seqno = queryWalletSeqno(fromAddress);
            MultiChainSignRaws.TonRaw raw = MultiChainSignRaws.TonRaw.builder()
                    .fromAddress(fromAddress)
                    .toAddress(address)
                    .nanoAmount(nanoAmount)
                    .seqno(seqno)
                    .validUntil(Instant.now().getEpochSecond() + 300)
                    .privateKey(fromPrivateKey)
                    .build();
            JSONObject signedJson = JSONObject.parseObject(coolSign(raw));
            return broadcastBoc(signedJson.getString("boc"));
        } catch (Exception e) {
            log.error("[TON] 原生 TON 转账失败 to={}, amount={}", address, amount, e);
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
            long jettonUnits = amount.multiply(BigDecimal.TEN.pow(decimals)).longValue();
            long seqno = queryWalletSeqno(fromAddress);
            MultiChainSignRaws.TonRaw raw = MultiChainSignRaws.TonRaw.builder()
                    .fromAddress(fromAddress)
                    .toAddress(address)
                    .nanoAmount(jettonUnits)
                    .seqno(seqno)
                    .validUntil(Instant.now().getEpochSecond() + 300)
                    .privateKey(fromPrivateKey)
                    .build();
            JSONObject signedJson = JSONObject.parseObject(coolSign(raw));
            return broadcastBoc(signedJson.getString("boc"));
        } catch (Exception e) {
            log.error("[TON] Jetton 代币转账失败 master={}, to={}, amount={}", contract, address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public BigDecimal getGas() {
        return DEFAULT_TON_GAS;
    }

    @Override
    public BigDecimal getBalance(String address) {
        try {
            JSONObject resp = getJson("/getAddressBalance?address=" + URLEncodeUtil.encode(address));
            String nanoStr = resp.getString("result");
            if (!StringUtils.hasText(nanoStr)) {
                return BigDecimal.ZERO;
            }
            return new BigDecimal(nanoStr).divide(NANOTON_PER_TON, 9, RoundingMode.DOWN);
        } catch (Exception e) {
            log.error("[TON] 查询 TON 余额失败 address={}", address, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public BigDecimal getTokenBalance(String address, String jettonMaster) {
        return BigDecimal.ZERO;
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
        return Chain.TON.name();
    }

    private long queryWalletSeqno(String address) {
        try {
            JSONObject payload = new JSONObject();
            payload.put("address", address);
            payload.put("method", "seqno");
            payload.put("stack", Collections.emptyList());
            JSONObject resp = postJson("/runGetMethod", payload);
            JSONObject res = resp.getJSONObject("result");
            if (res != null && res.getIntValue("exit_code") == 0 && res.getJSONArray("stack") != null
                    && !res.getJSONArray("stack").isEmpty()) {
                String hexVal = res.getJSONArray("stack").getJSONArray(0).getString(1);
                return Long.decode(hexVal);
            }
        } catch (Exception ignored) {
        }
        return 0L;
    }

    private String coolSign(MultiChainSignRaws.TonRaw raw) {
        RequestData<?> req = CoolWalletFormatParam.formatParma(raw, Chain.TON);
        String body = HttpUtil.createPost(coolWalletUrl + "/sign/ton")
                .header("Content-Type", "application/json")
                .body(JSONObject.toJSONString(req))
                .execute().body();
        CommonResult<?> result = JSONObject.parseObject(body, CommonResult.class);
        if (result != null && Integer.valueOf(0).equals(result.getCode())) {
            return (String) result.getData();
        }
        throw new IllegalStateException("Cold wallet TON sign failed: " + body);
    }

    private String broadcastBoc(String bocBase64) {
        JSONObject req = new JSONObject();
        req.put("boc", bocBase64);
        JSONObject resp = postJson("/sendBocReturnHash", req);
        JSONObject res = resp.getJSONObject("result");
        if (res == null || res.getString("hash") == null) {
            throw new IllegalStateException("TON sendBocReturnHash failed: " + resp);
        }
        return res.getString("hash");
    }

    private JSONObject getJson(String path) {
        HttpRequest req = HttpUtil.createGet(cleanBaseUrl() + path).timeout(15000);
        if (StringUtils.hasText(apiKey)) {
            req.header("X-API-Key", apiKey);
        }
        return JSONObject.parseObject(req.execute().body());
    }

    private JSONObject postJson(String path, JSONObject body) {
        HttpRequest req = HttpUtil.createPost(cleanBaseUrl() + path)
                .header("Content-Type", "application/json")
                .timeout(15000)
                .body(body.toJSONString());
        if (StringUtils.hasText(apiKey)) {
            req.header("X-API-Key", apiKey);
        }
        return JSONObject.parseObject(req.execute().body());
    }

    private String cleanBaseUrl() {
        return rpcAddress.endsWith("/") ? rpcAddress.substring(0, rpcAddress.length() - 1) : rpcAddress;
    }
}
