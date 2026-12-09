package com.dhlyf.walletservice.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.dhlyf.walletdao.mybatis.mapper.AccountMapper;
import com.dhlyf.walletdao.mybatis.mapper.AccountTransactionMapper;
import com.dhlyf.walletdao.mybatis.mapper.CollectMapper;
import com.dhlyf.walletdao.mybatis.orm.*;
import com.dhlyf.walletmodel.common.AccountTransactionType;
import com.dhlyf.walletmodel.common.CoinType;
import com.dhlyf.walletservice.service.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;

@Service
@Slf4j
public class CollectServiceImpl extends ServiceImpl<CollectMapper, Collect> implements CollectService {

    @Autowired
    private AddressServiceImpl addressService;
    @Autowired
    private FeeTransferService feeTransferService;
    @Autowired
    private ContractService contractService;
    @Autowired
    private AccountService accountService;
    @Autowired
    private AccountMapper accountMapper;
    @Autowired
    private AccountTransactionMapper accountTransactionMapper;
    @Autowired
    private DepositService depositService;
    @Autowired
    private ChainService chainService;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Value("${wallet.collectAddress}")
    private String collectAddress;

    @Override
    public void collectAccount() {
        if (!StringUtils.hasText(collectAddress)) {
            log.warn("未配置归集目标地址 wallet.collectAddress，跳过归集");
            return;
        }
        LambdaQueryWrapper<Coin> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Coin::getChainType, chainService.getChain());
        List<Coin> coinList = contractService.list(queryWrapper);
        if (CollectionUtils.isEmpty(coinList)) {
            return;
        }

        TransactionTemplate requiresNewTx = new TransactionTemplate(transactionManager);
        requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        for (Coin coin : coinList) {
            BigDecimal minCollectAmount = coin.getMinCollectAmount() == null ? BigDecimal.ZERO : coin.getMinCollectAmount();
            List<Account> accountList = accountService.listByCoinAndAmount(coin.getId(), minCollectAmount);
            if (CollectionUtils.isEmpty(accountList)) {
                continue;
            }
            for (Account snapshot : accountList) {
                try {
                    requiresNewTx.executeWithoutResult(status -> collectAccountOne(coin, snapshot));
                } catch (Exception e) {
                    String msg = e.getMessage() != null ? e.getMessage() : "";
                    if (msg.contains("MULTISIG_PENDING_QUORUM:")) {
                        log.info("归集账户 ID:{} 已发起冷钱包 M-of-N 多签提案并挂起等待审批放行: {}", snapshot.getId(), msg);
                    } else {
                        log.error("归集账户 ID:{} 失败并已独立回滚: {}", snapshot.getId(), msg, e);
                    }
                }
            }
        }
    }

    @Override
    public void collectAccountOne(Coin coin, Account snapshot) {
        // 在独立新事务内使用 FOR UPDATE 重新锁定并读取最新余额，消除并发入账竞态
        Account lockedAccount = accountMapper.selectByIdForUpdate(snapshot.getId());
        if (lockedAccount == null || lockedAccount.getAddress().equalsIgnoreCase(collectAddress)) {
            return;
        }
        BigDecimal minCollect = coin.getMinCollectAmount() == null ? BigDecimal.ZERO : coin.getMinCollectAmount();
        BigDecimal balance = lockedAccount.getBalance();
        if (balance == null || balance.compareTo(BigDecimal.ZERO) <= 0 || balance.compareTo(minCollect) < 0) {
            return;
        }

        Address dbAddress = addressService.getByAddress(lockedAccount.getAddress());
        if (dbAddress == null) {
            log.warn("归集跳过：未找到受管充值地址元数据 address={}", lockedAccount.getAddress());
            return;
        }

        BigDecimal fee = chainService.processCollectGas(coin, lockedAccount);
        if (fee == null || fee.compareTo(BigDecimal.ZERO) < 0) {
            log.info("账户 {} Gas 预处理未就绪或已派发补给，等待下周期归集", lockedAccount.getAddress());
            return;
        }

        if (CoinType.main.name().equals(coin.getType())) {
            BigDecimal collectAmount = balance.subtract(fee);
            if (collectAmount.compareTo(BigDecimal.ZERO) <= 0) {
                log.warn("主链币余额 {} 不足以覆盖归集手续费 {}，跳过归集", balance, fee);
                return;
            }

            // 修复账实不平漏洞：链上实际支出为 collectAmount + fee = balance，账面必须全额扣减 balance 归零
            AccountTransaction tx = new AccountTransaction();
            tx.setAccountId(lockedAccount.getId());
            tx.setCoinId(coin.getId());
            tx.setCoinName(coin.getCoinName());
            tx.setType(AccountTransactionType.collect.name());
            tx.setFromAddress(lockedAccount.getAddress());
            tx.setToAddress(collectAddress);
            tx.setAmount(balance);
            tx.setRealAmount(collectAmount);
            tx.setFee(fee);
            tx.setRefId(0L);
            tx.setChainType(chainService.getChain());
            accountService.transfer(tx);

            String hash = chainService.transfer(collectAddress, collectAmount, lockedAccount.getAddress());
            log.info("主链币归集上链成功 accountId={}, amount={}, fee={}, hash={}",
                    lockedAccount.getId(), collectAmount, fee, hash);

            saveCollectAndMarkDeposits(coin, lockedAccount, tx, collectAmount, hash);

        } else if (CoinType.token.name().equals(coin.getType())) {
            BigDecimal nativeBalance = chainService.getBalance(lockedAccount.getAddress());
            if (nativeBalance.compareTo(fee) < 0) {
                feeTransfer(lockedAccount, fee);
                return;
            }

            AccountTransaction tx = new AccountTransaction();
            tx.setAccountId(lockedAccount.getId());
            tx.setCoinId(coin.getId());
            tx.setCoinName(coin.getCoinName());
            tx.setType(AccountTransactionType.collect.name());
            tx.setFromAddress(lockedAccount.getAddress());
            tx.setToAddress(collectAddress);
            tx.setAmount(balance);
            tx.setRealAmount(balance);
            tx.setFee(fee);
            tx.setRefId(0L);
            tx.setChainType(chainService.getChain());
            accountService.transfer(tx);

            String hash = chainService.transferToken(coin.getAddress(), coin.getCoinDecimals(),
                    collectAddress, balance, dbAddress.getAddress());
            log.info("代币归集上链成功 accountId={}, amount={}, hash={}", lockedAccount.getId(), balance, hash);

            saveCollectAndMarkDeposits(coin, lockedAccount, tx, balance, hash);
        }
    }

    private void saveCollectAndMarkDeposits(Coin coin, Account account, AccountTransaction tx,
                                            BigDecimal collectAmount, String hash) {
        Collect collect = new Collect();
        collect.setTransactionId(tx.getId());
        collect.setCoinId(coin.getId());
        collect.setCoinName(coin.getCoinName());
        collect.setType(coin.getType());
        collect.setContractAddress(coin.getAddress());
        collect.setCollectFromAddress(account.getAddress());
        collect.setCollectToAddress(collectAddress);
        collect.setCollectAmount(collectAmount);
        collect.setCollectHash(hash);
        collect.setChainType(chainService.getChain());
        save(collect);

        tx.setRefId(collect.getId());
        accountTransactionMapper.updateById(tx);

        // 同步将该地址下对应币种的充值记录标记为已归集 (is_collect = 1)
        LambdaUpdateWrapper<Deposit> markCollected = new LambdaUpdateWrapper<>();
        markCollected.eq(Deposit::getChainType, chainService.getChain())
                .eq(Deposit::getToAddress, account.getAddress())
                .eq(Deposit::getCoinId, coin.getId())
                .eq(Deposit::getIsCollect, 0)
                .set(Deposit::getIsCollect, 1);
        depositService.update(markCollected);
    }

    public String feeTransfer(Account account, BigDecimal fee) {
        log.info("账户ID {} 地址 {} 开始由热钱包派发归集 Gas: {}", account.getId(), account.getAddress(), fee);
        String hash = chainService.transfer(account.getAddress(), fee);
        FeeTransfer feeTransfer = new FeeTransfer();
        feeTransfer.setAccountId(account.getId());
        feeTransfer.setFromAddress(chainService.getHotWalletAddress());
        feeTransfer.setToAddress(account.getAddress());
        feeTransfer.setAmount(fee);
        feeTransfer.setTxid(hash);
        feeTransfer.setStatus(1);
        feeTransfer.setChainType(chainService.getChain());
        feeTransferService.save(feeTransfer);
        return hash;
    }
}
