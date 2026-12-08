package com.dhlyf.walletbsc.service;

import com.dhlyf.walletbsc.util.EthUtil;
import com.dhlyf.walletdao.mybatis.orm.Account;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletdao.mybatis.orm.FeeTransfer;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CoinType;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletservice.service.FeeTransferService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

@Service
@Slf4j
public class ETHChainServiceImpl implements ChainService {

    @Autowired
    private FeeTransferService feeTransferService;
    @Autowired
    private ContractService contractService;

    @Override
    public Long getNowBlockNumber() {
        return EthUtil.getNowBlockNumber();
    }

    @Override
    public String transferToken(String contract, Integer coinDecimals, String address, BigDecimal amount) {
        return EthUtil.transferErc20Raw(contract, coinDecimals, address, amount);
    }

    @Override
    public String transfer(String address, BigDecimal amount) {
        return EthUtil.transferEthRaw(address, amount);
    }

    @Override
    public String transfer(String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        return EthUtil.transferEthRaw(address, amount, fromAddress, fromPrivateKey);
    }

    @Override
    public String transferToken(String contract, Integer coinDecimals, String address, BigDecimal amount, String fromAddress, String fromPrivateKey) {
        return EthUtil.transferErc20Raw(contract, coinDecimals, address, amount, fromAddress, fromPrivateKey);
    }

    @Override
    public BigDecimal getGas() {
        return new BigDecimal("0.002");
    }

    @Override
    public BigDecimal getBalance(String address) {
        return EthUtil.getBalance(address);
    }

    @Override
    public BigDecimal getTokenBalance(String address, String contractAddress) {
        try {
            Coin coin = contractService.getByAddress(contractAddress);
            int decimals = (coin != null && coin.getCoinDecimals() != null) ? coin.getCoinDecimals() : 18;
            BigInteger raw = new EthUtil().getBalanceOfCoin(address, contractAddress);
            if (raw == null) {
                return BigDecimal.ZERO;
            }
            return new BigDecimal(raw).divide(BigDecimal.TEN.pow(decimals), decimals, RoundingMode.DOWN);
        } catch (Exception e) {
            log.error("查询代币余额异常 address={}, contract={}", address, contractAddress, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public String getHotWalletAddress() {
        return EthUtil.getHotWalletAddress();
    }

    private static final BigInteger ETH_GAS_LIMIT = BigInteger.valueOf(21000);
    private static final BigInteger TOKEN_GAS_LIMIT = BigInteger.valueOf(100000);

    @Override
    public BigDecimal processCollectGas(Coin coin, Account account) {
        try {
            BigInteger gasPrice = EthUtil.getGasPrice();
            BigInteger limit = CoinType.token.name().equals(coin.getType()) ? TOKEN_GAS_LIMIT : ETH_GAS_LIMIT;
            BigInteger feeInWei = gasPrice.multiply(limit);
            BigDecimal fee = new BigDecimal(feeInWei).divide(new BigDecimal("1000000000000000000"), 18, RoundingMode.UP);

            BigDecimal balance = getBalance(account.getAddress());
            if (balance.compareTo(fee) < 0) {
                if (CoinType.token.name().equals(coin.getType())) {
                    feeTransfer(account, fee);
                }
                return null;
            }
            if (CoinType.main.name().equals(coin.getType()) || CoinType.token.name().equals(coin.getType())) {
                return fee;
            }
            log.error("币种类型错误，coinId:{} coinType:{}", coin.getId(), coin.getType());
        } catch (Exception e) {
            log.error("计算归集 Gas 失败", e);
        }
        return null;
    }

    public String feeTransfer(Account account, BigDecimal fee) {
        log.info("账户ID {} 地址 {} 开始打手续费", account.getId(), account.getAddress());
        String hash = EthUtil.transferEthRaw(account.getAddress(), fee);
        log.info("账户ID {} 地址 {} 手续费转账成功，hash:{}", account.getId(), account.getAddress(), hash);
        FeeTransfer feeTransfer = new FeeTransfer();
        feeTransfer.setAccountId(account.getId());
        feeTransfer.setFromAddress(EthUtil.getHotWalletAddress());
        feeTransfer.setToAddress(account.getAddress());
        feeTransfer.setAmount(fee);
        feeTransfer.setTxid(hash);
        feeTransfer.setStatus(1);
        feeTransfer.setChainType(this.getChain());
        feeTransferService.save(feeTransfer);
        return hash;
    }

    @Override
    public String getChain() {
        return Chain.BNB.name();
    }
}
