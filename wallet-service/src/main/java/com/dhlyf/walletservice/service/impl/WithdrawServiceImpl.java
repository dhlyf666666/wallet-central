package com.dhlyf.walletservice.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.dhlyf.walletdao.mybatis.mapper.WithdrawMapper;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletdao.mybatis.orm.Withdraw;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CoinType;
import com.dhlyf.walletmodel.common.WithdrawStatus;
import com.dhlyf.walletmodel.web.req.hook.WithdrawHookRequests;
import com.dhlyf.walletmodel.web.req.hook.WithdrawOrderVO;
import com.dhlyf.walletservice.hook.WithdrawLifecycleHook;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletservice.service.WithdrawService;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Slf4j
public class WithdrawServiceImpl extends ServiceImpl<WithdrawMapper, Withdraw> implements WithdrawService {

    @Autowired
    private ContractService contractService;
    @Autowired
    private ChainService chainService;
    @Autowired
    private WithdrawLifecycleHook withdrawLifecycleHook;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Override
    public List<Withdraw> findByWithdraw(Withdraw withdraw) {
        QueryWrapper<Withdraw> queryWrapper = new QueryWrapper<>();
        queryWrapper.setEntity(withdraw);
        return baseMapper.selectList(queryWrapper);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Override
    public void updateByRequiresNew(Withdraw withdraw) {
        new TransactionTemplate(transactionManager) {{
            setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }}.executeWithoutResult(status -> updateById(withdraw));
    }

    @Override
    public void pullWithdraw() {
        Chain currentChain = Chain.valueOf(chainService.getChain());
        Long lastBizId = getMaxBizId(currentChain.name());

        List<WithdrawOrderVO> withdrawList = withdrawLifecycleHook.pullPendingWithdraws(currentChain, lastBizId);
        if (CollectionUtils.isEmpty(withdrawList)) {
            return;
        }
        List<Withdraw> saveWithdrawList = new ArrayList<>();
        for (WithdrawOrderVO bizWithdraw : withdrawList) {
            if (bizWithdraw == null || !StringUtils.hasText(bizWithdraw.getAddress())
                    || bizWithdraw.getRealMoney() == null
                    || bizWithdraw.getRealMoney().compareTo(BigDecimal.ZERO) <= 0) {
                log.warn("拒绝非法或非正金额提现单: {}", bizWithdraw);
                continue;
            }
            if (bizWithdraw.getId() != null && isExistBizId(bizWithdraw.getId())) {
                continue;
            }
            if (StringUtils.hasText(bizWithdraw.getChainType())
                    && !currentChain.name().equalsIgnoreCase(bizWithdraw.getChainType())) {
                continue;
            }

            Withdraw withdraw = new Withdraw();
            Integer txType = bizWithdraw.getTransactionType() == null ? 0 : bizWithdraw.getTransactionType();
            if (Integer.valueOf(0).equals(txType)) {
                Coin coin = contractService.getByType(CoinType.main, currentChain);
                withdraw.setCoinName(coin != null ? coin.getCoinName() : currentChain.getMainSymbol());
            } else {
                Coin coin = contractService.getByAddress(bizWithdraw.getContractAddress());
                if (coin != null) {
                    withdraw.setCoinName(coin.getCoinName());
                }
            }

            withdraw.setBizId(bizWithdraw.getId());
            withdraw.setAddress(bizWithdraw.getAddress().trim());
            withdraw.setAmount(bizWithdraw.getRealMoney());
            withdraw.setContract(StringUtils.hasText(bizWithdraw.getContractAddress())
                    ? bizWithdraw.getContractAddress().trim() : "0");
            withdraw.setStatus(WithdrawStatus.SAVED.getValue());
            withdraw.setTransactionType(txType);
            withdraw.setChainType(currentChain.name());
            saveWithdrawList.add(withdraw);
        }
        if (!saveWithdrawList.isEmpty()) {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> saveBatch(saveWithdrawList));
            log.info("拉取并入库提现单数量: {}, chain: {}", saveWithdrawList.size(), currentChain);
        }
    }

    @Override
    public void handleWithdraw() {
        MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));
        try {
            List<Integer> claimableStatuses = List.of(
                    WithdrawStatus.SAVED.getValue(),
                    WithdrawStatus.BALANCE_NOT_ENOUGH.getValue()
            );

            LambdaQueryWrapper<Withdraw> queryWrapper = new LambdaQueryWrapper<>();
            queryWrapper.in(Withdraw::getStatus, claimableStatuses)
                    .eq(Withdraw::getChainType, chainService.getChain());
            List<Withdraw> withdrawList = list(queryWrapper);
            if (CollectionUtils.isEmpty(withdrawList)) {
                return;
            }

            TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
            requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

            String hotWalletAddr = chainService.getHotWalletAddress();
            for (Withdraw withdraw : withdrawList) {
                MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));
                try {
                    if (StringUtils.hasText(withdraw.getHash())
                            || withdraw.getAmount() == null
                            || withdraw.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
                        continue;
                    }

                    // 独立事务 CAS 乐观锁抢占状态为 PENDING(1)，彻底杜绝并发或异常回滚导致的重复出金双花漏洞
                    Boolean claimed = requiresNew.execute(status -> {
                        LambdaUpdateWrapper<Withdraw> cas = new LambdaUpdateWrapper<>();
                        cas.eq(Withdraw::getId, withdraw.getId())
                                .in(Withdraw::getStatus, claimableStatuses)
                                .and(w -> w.isNull(Withdraw::getHash).or().eq(Withdraw::getHash, ""))
                                .set(Withdraw::getStatus, WithdrawStatus.PENDING.getValue());
                        return update(cas);
                    });
                    if (!Boolean.TRUE.equals(claimed)) {
                        continue;
                    }
                    withdraw.setStatus(WithdrawStatus.PENDING.getValue());

                    String txid;
                    if (Integer.valueOf(1).equals(withdraw.getTransactionType())) {
                        Coin coin = contractService.getByAddress(withdraw.getContract());
                        if (coin == null) {
                            log.error("提现ID：{} 合约地址未配置: {}", withdraw.getId(), withdraw.getContract());
                            continue;
                        }
                        BigDecimal tokenBalance = chainService.getTokenBalance(hotWalletAddr, coin.getAddress());
                        if (tokenBalance.compareTo(withdraw.getAmount()) < 0) {
                            log.warn("提现ID：{} 热钱包代币余额不足 need={}, have={}",
                                    withdraw.getId(), withdraw.getAmount(), tokenBalance);
                            withdraw.setStatus(WithdrawStatus.BALANCE_NOT_ENOUGH.getValue());
                            updateByRequiresNew(withdraw);
                            continue;
                        }
                        txid = chainService.transferToken(withdraw.getContract(), coin.getCoinDecimals(),
                                withdraw.getAddress(), withdraw.getAmount());
                    } else if (Integer.valueOf(0).equals(withdraw.getTransactionType())) {
                        BigDecimal balance = chainService.getBalance(hotWalletAddr);
                        BigDecimal requiredWithGas = withdraw.getAmount().add(chainService.getGas());
                        if (balance.compareTo(requiredWithGas) < 0) {
                            log.warn("提现ID：{} 热钱包主链币余额不足(含预估Gas) need={}, have={}",
                                    withdraw.getId(), requiredWithGas, balance);
                            withdraw.setStatus(WithdrawStatus.BALANCE_NOT_ENOUGH.getValue());
                            updateByRequiresNew(withdraw);
                            continue;
                        }
                        txid = chainService.transfer(withdraw.getAddress(), withdraw.getAmount());
                    } else {
                        log.error("提现ID：{} 未知交易类型: {}", withdraw.getId(), withdraw.getTransactionType());
                        continue;
                    }

                    if (StringUtils.hasText(txid)) {
                        withdraw.setHash(txid);
                        withdraw.setStatus(WithdrawStatus.HASHED.getValue());
                        updateByRequiresNew(withdraw);
                        log.info("提现ID：{} 广播上链并独立持久化完成 txid={}", withdraw.getId(), txid);
                    }
                } catch (Exception e) {
                    String errMsg = e.getMessage() != null ? e.getMessage()
                            : (e.getCause() != null ? e.getCause().getMessage() : "");
                    if (errMsg != null && errMsg.contains("MULTISIG_PENDING_QUORUM:")) {
                        requiresNew.executeWithoutResult(status -> {
                            LambdaUpdateWrapper<Withdraw> release = new LambdaUpdateWrapper<>();
                            release.eq(Withdraw::getId, withdraw.getId())
                                    .eq(Withdraw::getStatus, WithdrawStatus.PENDING.getValue())
                                    .and(w -> w.isNull(Withdraw::getHash).or().eq(Withdraw::getHash, ""))
                                    .set(Withdraw::getStatus, WithdrawStatus.SAVED.getValue());
                            update(release);
                        });
                        log.info("提现ID：{} 等待冷钱包 M-of-N 多签审批放行（未广播上链，已保持 SAVED 队列等待仲裁完成）: {}",
                                withdraw.getId(), errMsg);
                    } else {
                        log.error("提现ID：{} 上链执行异常（状态保留 PENDING 待人工核验防双花）", withdraw.getId(), e);
                    }
                } finally {
                    MDC.remove("uuid");
                }
            }
        } finally {
            MDC.remove("uuid");
        }
    }

    @Override
    public void pushWithdraw() {
        Chain currentChain = Chain.valueOf(chainService.getChain());
        LambdaQueryWrapper<Withdraw> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Withdraw::getStatus, WithdrawStatus.HASHED.getValue())
                .eq(Withdraw::getChainType, currentChain.name());
        List<Withdraw> withdrawList = list(queryWrapper);
        if (!CollectionUtils.isEmpty(withdrawList)) {
            for (Withdraw withdraw : withdrawList) {
                Thread.startVirtualThread(() -> {
                    try {
                        MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));
                        WithdrawHookRequests.PushReq pushReq = WithdrawHookRequests.PushReq.builder()
                                .bizId(withdraw.getBizId())
                                .withdrawId(withdraw.getId())
                                .hash(withdraw.getHash())
                                .address(withdraw.getAddress())
                                .amount(withdraw.getAmount())
                                .build();
                        if (withdrawLifecycleHook.onWithdrawHashed(currentChain, pushReq)) {
                            LambdaUpdateWrapper<Withdraw> uw = new LambdaUpdateWrapper<>();
                            uw.eq(Withdraw::getId, withdraw.getId())
                                    .eq(Withdraw::getStatus, WithdrawStatus.HASHED.getValue())
                                    .set(Withdraw::getStatus, WithdrawStatus.PUSHED.getValue());
                            update(uw);
                        }
                    } finally {
                        MDC.remove("uuid");
                    }
                });
            }
        }
    }

    @Override
    public void cancelWithdraw() {
        Chain currentChain = Chain.valueOf(chainService.getChain());
        LambdaQueryWrapper<Withdraw> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Withdraw::getStatus, WithdrawStatus.WAIT_CANCEL.getValue())
                .eq(Withdraw::getChainType, currentChain.name());
        List<Withdraw> withdrawList = list(queryWrapper);
        if (!CollectionUtils.isEmpty(withdrawList)) {
            for (Withdraw withdraw : withdrawList) {
                Thread.startVirtualThread(() -> {
                    try {
                        MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));
                        WithdrawHookRequests.CancelReq cancelReq = WithdrawHookRequests.CancelReq.builder()
                                .id(withdraw.getBizId())
                                .withdrawId(withdraw.getId())
                                .reason("CANCELLED_BY_WALLET")
                                .build();
                        if (withdrawLifecycleHook.onWithdrawCancelled(currentChain, cancelReq)) {
                            LambdaUpdateWrapper<Withdraw> uw = new LambdaUpdateWrapper<>();
                            uw.eq(Withdraw::getId, withdraw.getId())
                                    .eq(Withdraw::getStatus, WithdrawStatus.WAIT_CANCEL.getValue())
                                    .set(Withdraw::getStatus, WithdrawStatus.CANCEL.getValue());
                            update(uw);
                        }
                    } finally {
                        MDC.remove("uuid");
                    }
                });
            }
        }
    }

    public Long getMaxBizId(String chainType) {
        QueryWrapper<Withdraw> qw = new QueryWrapper<>();
        qw.select("COALESCE(MAX(biz_id), 0) AS bizId").eq("chain_type", chainType);
        Withdraw one = getOne(qw, false);
        return (one != null && one.getBizId() != null) ? one.getBizId() : 0L;
    }

    public boolean isExistBizId(Long bizId) {
        LambdaQueryWrapper<Withdraw> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Withdraw::getBizId, bizId).eq(Withdraw::getChainType, chainService.getChain());
        return count(queryWrapper) > 0;
    }
}
