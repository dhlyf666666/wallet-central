package com.dhlyf.walletevm.service;

import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONObject;
import com.dhlyf.walletdao.mybatis.orm.Account;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletdao.mybatis.orm.FeeTransfer;
import com.dhlyf.walletevm.config.EvmWalletProperties;
import com.dhlyf.walletmodel.common.CoinType;
import com.dhlyf.walletmodel.common.CommonResult;
import com.dhlyf.walletmodel.common.WalletException;
import com.dhlyf.walletmodel.common.WalletResult;
import com.dhlyf.walletmodel.web.req.RequestData;
import com.dhlyf.walletmodel.web.req.cool.CoolWalletFormatParam;
import com.dhlyf.walletmodel.web.req.cool.EvmRaw;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletservice.service.FeeTransferService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.DefaultBlockParameterNumber;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.response.*;
import org.web3j.protocol.http.HttpService;
import org.web3j.utils.Convert;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 通用 EVM 公链服务实现（支持原生币与 ERC-20 代币查询、归集 Gas 估算与冷钱包离线签名广播）
 */
@Slf4j
@RequiredArgsConstructor
public class ConfigurableEvmChainService implements ChainService {

    private static final BigInteger NATIVE_GAS_LIMIT = BigInteger.valueOf(21_000L);
    private static final BigInteger TOKEN_GAS_LIMIT = BigInteger.valueOf(100_000L);
    private static final BigDecimal WEI_IN_ETHER = new BigDecimal("1000000000000000000");

    private final EvmWalletProperties properties;
    private final ContractService contractService;
    private final FeeTransferService feeTransferService;

    @Value("${coolwallet.url}")
    private String coolWalletUrl;

    private Web3j web3j;

    @PostConstruct
    public void init() {
        this.web3j = Web3j.build(new HttpService(properties.getRpcAddress()));
        log.info("[EVM-CORE] 已初始化 {} 链 RPC 客户端 url={}, chainId={}",
                properties.getChain(), properties.getRpcAddress(), properties.resolvedChainId());
    }

    public Web3j web3j() {
        return web3j;
    }

    @Override
    public Long getNowBlockNumber() {
        try {
            return web3j.ethBlockNumber().send().getBlockNumber().longValue();
        } catch (IOException e) {
            log.error("[{}] 获取最新区块高度异常: {}", getChain(), e.getMessage());
            return 0L;
        }
    }

    public List<EthBlock.TransactionResult> getBlockTransactions(long blockNumber) {
        try {
            EthBlock block = web3j.ethGetBlockByNumber(new DefaultBlockParameterNumber(blockNumber), true).send();
            return block.getBlock() != null ? block.getBlock().getTransactions() : Collections.emptyList();
        } catch (Exception e) {
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg("Failed to fetch block " + blockNumber + ": " + e.getMessage())
                    .build();
        }
    }

    public Transaction getTransactionByHash(String hash) throws IOException {
        return web3j.ethGetTransactionByHash(hash).send().getResult();
    }

    public EthGetTransactionReceipt getTransactionReceipt(String hash) throws IOException {
        return web3j.ethGetTransactionReceipt(hash).send();
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return transfer(address, amount, properties.getHotWalletAddress(), properties.getHotWalletPrivateKey());
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        try {
            BigInteger nonce = web3j.ethGetTransactionCount(fromAddress, DefaultBlockParameterName.LATEST)
                    .send().getTransactionCount();
            BigInteger gasPrice = web3j.ethGasPrice().send().getGasPrice();

            EvmRaw raw = EvmRaw.builder()
                    .type(0)
                    .chainId(properties.resolvedChainId())
                    .nonce(nonce)
                    .toAddress(address)
                    .privateKey(fromPrivateKey)
                    .gasPrice(gasPrice)
                    .gasLimit(NATIVE_GAS_LIMIT)
                    .value(amount.multiply(WEI_IN_ETHER).toBigInteger())
                    .build();

            String signedHex = coolSign(raw);
            return broadcastRawTx(signedHex);
        } catch (Exception e) {
            log.error("[{}] 原生币转账失败 to={}, amount={}", getChain(), address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public String transferToken(String contract, Integer coinDecimals, String address, BigDecimal amount) {
        return transferToken(contract, coinDecimals, address, amount,
                properties.getHotWalletAddress(), properties.getHotWalletPrivateKey());
    }

    @Override
    public String transferToken(String contract, Integer coinDecimals, String address, BigDecimal amount,
                                String fromAddress, String fromPrivateKey) {
        try {
            BigInteger nonce = web3j.ethGetTransactionCount(fromAddress, DefaultBlockParameterName.LATEST)
                    .send().getTransactionCount();
            BigInteger gasPrice = web3j.ethGasPrice().send().getGasPrice();

            BigInteger tokenUnits = amount.multiply(BigDecimal.TEN.pow(coinDecimals)).toBigInteger();
            Function fn = new Function("transfer",
                    Arrays.asList(new Address(address), new Uint256(tokenUnits)),
                    Collections.emptyList());

            EvmRaw raw = EvmRaw.builder()
                    .type(1)
                    .chainId(properties.resolvedChainId())
                    .nonce(nonce)
                    .contractAddress(contract)
                    .privateKey(fromPrivateKey)
                    .gasPrice(gasPrice)
                    .gasLimit(TOKEN_GAS_LIMIT)
                    .data(FunctionEncoder.encode(fn))
                    .build();

            String signedHex = coolSign(raw);
            return broadcastRawTx(signedHex);
        } catch (Exception e) {
            log.error("[{}] ERC20 转账失败 contract={}, to={}, amount={}", getChain(), contract, address, amount, e);
            throw new WalletException.Builder()
                    .code(WalletResult.UNKNOWN_ERROR.getCode())
                    .msg(e.getMessage())
                    .build();
        }
    }

    @Override
    public BigDecimal getBalance(String address) {
        try {
            EthGetBalance resp = web3j.ethGetBalance(address, DefaultBlockParameterName.LATEST).send();
            return Convert.fromWei(resp.getBalance().toString(), Convert.Unit.ETHER);
        } catch (Exception e) {
            log.error("[{}] 查询主链币余额失败 address={}", getChain(), address, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public BigDecimal getTokenBalance(String address, String contractAddress) {
        try {
            Coin coin = contractService.getByAddress(contractAddress);
            int decimals = (coin != null && coin.getCoinDecimals() != null) ? coin.getCoinDecimals() : 18;
            Function balanceOf = new Function("balanceOf",
                    Collections.singletonList(new Address(address)),
                    Collections.singletonList(new TypeReference<Uint256>() {
                    }));
            String val = web3j.ethCall(
                    org.web3j.protocol.core.methods.request.Transaction.createEthCallTransaction(
                            address, contractAddress, FunctionEncoder.encode(balanceOf)),
                    DefaultBlockParameterName.LATEST
            ).send().getValue();
            if (val == null || val.length() <= 2) {
                return BigDecimal.ZERO;
            }
            BigInteger raw = new BigInteger(val.substring(2), 16);
            return new BigDecimal(raw).divide(BigDecimal.TEN.pow(decimals), decimals, RoundingMode.DOWN);
        } catch (Exception e) {
            log.error("[{}] 查询代币余额失败 address={}, contract={}", getChain(), address, contractAddress, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public String getHotWalletAddress() {
        return properties.getHotWalletAddress();
    }

    @Override
    public BigDecimal processCollectGas(Coin coin, Account account) {
        try {
            BigInteger gasPrice = web3j.ethGasPrice().send().getGasPrice();
            BigInteger limit = CoinType.token.name().equals(coin.getType()) ? TOKEN_GAS_LIMIT : NATIVE_GAS_LIMIT;
            BigDecimal fee = new BigDecimal(gasPrice.multiply(limit))
                    .divide(WEI_IN_ETHER, 18, RoundingMode.UP);

            BigDecimal balance = getBalance(account.getAddress());
            if (balance.compareTo(fee) < 0) {
                if (CoinType.token.name().equals(coin.getType())) {
                    String hash = transfer(account.getAddress(), fee);
                    FeeTransfer ft = new FeeTransfer();
                    ft.setAccountId(account.getId());
                    ft.setFromAddress(getHotWalletAddress());
                    ft.setToAddress(account.getAddress());
                    ft.setAmount(fee);
                    ft.setTxid(hash);
                    ft.setStatus(1);
                    ft.setChainType(getChain());
                    feeTransferService.save(ft);
                }
                return null;
            }
            return fee;
        } catch (Exception e) {
            log.error("[{}] 计算归集手续费异常", getChain(), e);
            return null;
        }
    }

    @Override
    public String getChain() {
        return properties.getChain().name();
    }

    private String coolSign(EvmRaw raw) {
        RequestData<?> requestData = CoolWalletFormatParam.formatParma(raw, properties.getChain());
        String respBody = HttpUtil.createPost(coolWalletUrl + properties.resolvedSignPath())
                .header("Content-Type", "application/json")
                .body(JSONObject.toJSONString(requestData))
                .execute().body();
        CommonResult<?> result = JSONObject.parseObject(respBody, CommonResult.class);
        if (result != null && Integer.valueOf(0).equals(result.getCode())) {
            return (String) result.getData();
        }
        throw new WalletException.Builder()
                .code(WalletResult.UNKNOWN_ERROR.getCode())
                .msg("Cold wallet sign failed: " + respBody)
                .build();
    }

    private String broadcastRawTx(String signedHex) throws Exception {
        EthSendTransaction resp = web3j.ethSendRawTransaction(signedHex).send();
        if (resp.hasError()) {
            Response.Error err = resp.getError();
            throw new IllegalStateException("RPC error " + err.getCode() + ": " + err.getMessage());
        }
        return resp.getTransactionHash();
    }
}
