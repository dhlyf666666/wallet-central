package com.dhlyf.walletsol.service;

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
import com.dhlyf.walletmodel.web.req.cool.SolRaw;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.FeeTransferService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * Solana (SVM 原生 SOL 与 SPL Token) 公链服务实现
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SolChainServiceImpl implements ChainService {

    private static final BigDecimal LAMPORTS_PER_SOL = new BigDecimal("1000000000");
    private static final BigDecimal DEFAULT_SOL_FEE = new BigDecimal("0.000005");

    private final FeeTransferService feeTransferService;

    @Value("${sol.rpcAddress}")
    private String rpcAddress;

    @Value("${sol.hotWalletAddress}")
    private String hotWalletAddress;

    @Value("${sol.hotWalletPrivateKey}")
    private String hotWalletPrivateKey;

    @Value("${coolwallet.url}")
    private String coolWalletUrl;

    @Override
    public Long getNowBlockNumber() {
        try {
            JSONArray params = new JSONArray();
            params.add(Map.of("commitment", "confirmed"));
            JSONObject resp = rpcCall("getSlot", params);
            return resp.getLongValue("result");
        } catch (Exception e) {
            log.error("[SOL] 获取最新 Slot 高度失败: {}", e.getMessage());
            return 0L;
        }
    }

    public JSONObject getConfirmedBlock(long slot) {
        JSONArray params = new JSONArray();
        params.add(slot);
        params.add(Map.of(
                "encoding", "jsonParsed",
                "maxSupportedTransactionVersion", 0,
                "transactionDetails", "full",
                "rewards", false
        ));
        JSONObject resp = rpcCall("getBlock", params);
        if (resp.containsKey("error")) {
            JSONObject err = resp.getJSONObject("error");
            int code = err != null ? err.getIntValue("code") : 0;
            // Solana 跳过空 Slot (-32007 / -32009 / -32004) 属于正常共识行为，无需重试
            if (code == -32007 || code == -32009 || code == -32004) {
                return null;
            }
            throw new IllegalStateException("Solana getBlock error: " + resp.toJSONString());
        }
        return resp.getJSONObject("result");
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return transfer(address, amount, hotWalletAddress, hotWalletPrivateKey);
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        try {
            long lamports = amount.multiply(LAMPORTS_PER_SOL).longValue();
            SolRaw raw = SolRaw.builder()
                    .type(0)
                    .fromAddress(fromAddress)
                    .toAddress(address)
                    .amount(lamports)
                    .recentBlockhash(fetchLatestBlockhash())
                    .privateKey(fromPrivateKey)
                    .build();
            String wireBase64 = coolSign(raw);
            return broadcastWireTx(wireBase64);
        } catch (Exception e) {
            log.error("[SOL] SOL 原生币转账失败 to={}, amount={}", address, amount, e);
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
            String sourceAta = resolveTokenAccount(fromAddress, contract);
            String destAta = resolveTokenAccount(address, contract);

            SolRaw raw = SolRaw.builder()
                    .type(1)
                    .fromAddress(fromAddress)
                    .toAddress(address)
                    .mintAddress(contract)
                    .sourceTokenAccount(sourceAta)
                    .destTokenAccount(destAta)
                    .decimals(decimals)
                    .amount(rawUnits)
                    .recentBlockhash(fetchLatestBlockhash())
                    .privateKey(fromPrivateKey)
                    .build();
            String wireBase64 = coolSign(raw);
            return broadcastWireTx(wireBase64);
        } catch (Exception e) {
            log.error("[SOL] SPL Token 转账失败 mint={}, to={}, amount={}", contract, address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public BigDecimal getGas() {
        return DEFAULT_SOL_FEE;
    }

    @Override
    public BigDecimal getBalance(String address) {
        try {
            JSONArray params = new JSONArray(List.of(address, Map.of("commitment", "confirmed")));
            JSONObject resp = rpcCall("getBalance", params);
            JSONObject res = resp.getJSONObject("result");
            if (res == null) {
                return BigDecimal.ZERO;
            }
            return new BigDecimal(res.getLongValue("value"))
                    .divide(LAMPORTS_PER_SOL, 9, RoundingMode.DOWN);
        } catch (Exception e) {
            log.error("[SOL] 查询 SOL 余额失败 address={}", address, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public BigDecimal getTokenBalance(String address, String mintAddress) {
        try {
            JSONArray params = new JSONArray(List.of(
                    address,
                    Map.of("mint", mintAddress),
                    Map.of("encoding", "jsonParsed")
            ));
            JSONObject resp = rpcCall("getTokenAccountsByOwner", params);
            JSONObject res = resp.getJSONObject("result");
            if (res == null) {
                return BigDecimal.ZERO;
            }
            JSONArray values = res.getJSONArray("value");
            if (values == null || values.isEmpty()) {
                return BigDecimal.ZERO;
            }
            BigDecimal total = BigDecimal.ZERO;
            for (int i = 0; i < values.size(); i++) {
                JSONObject tokenAmount = values.getJSONObject(i)
                        .getJSONObject("account")
                        .getJSONObject("data")
                        .getJSONObject("parsed")
                        .getJSONObject("info")
                        .getJSONObject("tokenAmount");
                String uiStr = tokenAmount.getString("uiAmountString");
                if (uiStr != null) {
                    total = total.add(new BigDecimal(uiStr));
                }
            }
            return total;
        } catch (Exception e) {
            log.error("[SOL] 查询 SPL Token 余额失败 address={}, mint={}", address, mintAddress, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public String getHotWalletAddress() {
        return hotWalletAddress;
    }

    @Override
    public BigDecimal processCollectGas(Coin coin, Account account) {
        BigDecimal fee = getGas();
        BigDecimal solBalance = getBalance(account.getAddress());
        if (solBalance.compareTo(fee) < 0) {
            if (CoinType.token.name().equals(coin.getType())) {
                String txId = transfer(account.getAddress(), fee);
                FeeTransfer ft = new FeeTransfer();
                ft.setAccountId(account.getId());
                ft.setFromAddress(hotWalletAddress);
                ft.setToAddress(account.getAddress());
                ft.setAmount(fee);
                ft.setTxid(txId);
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
        return Chain.SOL.name();
    }

    private String fetchLatestBlockhash() {
        JSONArray params = new JSONArray(List.of(Map.of("commitment", "confirmed")));
        JSONObject resp = rpcCall("getLatestBlockhash", params);
        JSONObject res = resp.getJSONObject("result");
        if (res == null || res.getJSONObject("value") == null) {
            throw new IllegalStateException("Failed to fetch Solana latest blockhash: " + resp);
        }
        return res.getJSONObject("value").getString("blockhash");
    }

    private String resolveTokenAccount(String ownerAddress, String mintAddress) {
        JSONArray params = new JSONArray(List.of(
                ownerAddress,
                Map.of("mint", mintAddress),
                Map.of("encoding", "jsonParsed")
        ));
        JSONObject resp = rpcCall("getTokenAccountsByOwner", params);
        JSONObject res = resp.getJSONObject("result");
        if (res != null) {
            JSONArray values = res.getJSONArray("value");
            if (values != null && !values.isEmpty()) {
                return values.getJSONObject(0).getString("pubkey");
            }
        }
        return ownerAddress;
    }

    private String coolSign(SolRaw raw) {
        RequestData<?> req = CoolWalletFormatParam.formatParma(raw, Chain.SOL);
        String body = HttpUtil.createPost(coolWalletUrl + "/sign/sol")
                .header("Content-Type", "application/json")
                .body(JSONObject.toJSONString(req))
                .execute().body();
        CommonResult<?> result = JSONObject.parseObject(body, CommonResult.class);
        if (result != null && Integer.valueOf(0).equals(result.getCode())) {
            return (String) result.getData();
        }
        throw new IllegalStateException("Cold wallet Solana sign failed: " + body);
    }

    private String broadcastWireTx(String wireBase64) {
        JSONArray params = new JSONArray(List.of(wireBase64, Map.of("encoding", "base64")));
        JSONObject resp = rpcCall("sendTransaction", params);
        if (resp.containsKey("error")) {
            throw new IllegalStateException("Solana sendTransaction error: " + resp.getString("error"));
        }
        return resp.getString("result");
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
