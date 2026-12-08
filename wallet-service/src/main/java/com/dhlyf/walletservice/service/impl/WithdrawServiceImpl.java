package com.dhlyf.walletservice.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Slf4j
@Transactional
public class WithdrawServiceImpl extends ServiceImpl<WithdrawMapper, Withdraw> implements WithdrawService {

    @Autowired
    private ContractService contractService;
    @Autowired
    private ChainService chainService;
    @Autowired
    private WithdrawLifecycleHook withdrawLifecycleHook;

    //根据Withdraw中的属性查询提现信息
    @Override
    public List<Withdraw> findByWithdraw(Withdraw withdraw) {
        QueryWrapper<Withdraw> queryWrapper = new QueryWrapper<>();
        queryWrapper.setEntity(withdraw);
        return baseMapper.selectList(queryWrapper);
    }

    //启动一个新事务
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Override
    public void updateByRequiresNew(Withdraw withdraw) {
        this.updateById(withdraw);
    }

    @Override
    public void pullWithdraw() {
        Chain currentChain = Chain.valueOf(chainService.getChain());
        Long lastBizId = getMaxBizId(currentChain.name());

        List<WithdrawOrderVO> withdrawList = withdrawLifecycleHook.pullPendingWithdraws(currentChain, lastBizId);
        if (!CollectionUtils.isEmpty(withdrawList)) {
            List<Withdraw> saveWithdrawList = new ArrayList<>();
            for (WithdrawOrderVO bizWithdraw : withdrawList) {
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
                    if (coin != null) {
                        withdraw.setCoinName(coin.getCoinName());
                    } else {
                        withdraw.setCoinName(currentChain.name());
                    }
                } else {
                    Coin coin = contractService.getByAddress(bizWithdraw.getContractAddress());
                    if (coin != null) {
                        withdraw.setCoinName(coin.getCoinName());
                    }
                }

                withdraw.setBizId(bizWithdraw.getId());
                withdraw.setAddress(bizWithdraw.getAddress());
                withdraw.setAmount(bizWithdraw.getRealMoney());
                withdraw.setContract(StringUtils.hasText(bizWithdraw.getContractAddress())
                        ? bizWithdraw.getContractAddress() : "0");
                withdraw.setStatus(WithdrawStatus.SAVED.getValue());
                withdraw.setTransactionType(txType);
                withdraw.setChainType(currentChain.name());
                saveWithdrawList.add(withdraw);
            }
            if (!saveWithdrawList.isEmpty()) {
                saveBatch(saveWithdrawList);
                log.info("拉取并入库提现单数量: {}, chain: {}", saveWithdrawList.size(), currentChain);
            }
        }
    }

    @Override
    public void handleWithdraw() {
        MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));
        try {
            List<Integer> pendingStatus = new ArrayList<>();
            pendingStatus.add(WithdrawStatus.SAVED.getValue());
            pendingStatus.add(WithdrawStatus.BALANCE_NOT_ENOUGH.getValue());

            LambdaQueryWrapper<Withdraw> queryWrapper = new LambdaQueryWrapper<>();
            queryWrapper.in(Withdraw::getStatus, pendingStatus).eq(Withdraw::getChainType, chainService.getChain());
            List<Withdraw> withdrawList = list(queryWrapper);

            if (!CollectionUtils.isEmpty(withdrawList)) {
                String hotWalletAddr = chainService.getHotWalletAddress();
                for (Withdraw withdraw : withdrawList) {
                    MDC.put("uuid", UUID.randomUUID().toString().replaceAll("-", ""));
                    log.info("提现ID：{} , 提现地址：{} 开始处理", withdraw.getId(), withdraw.getAddress());
                    if (StringUtils.hasText(withdraw.getHash())) {
                        log.warn("提现ID：{} , 提现地址：{} 已经有hash了", withdraw.getId(), withdraw.getAddress());
                        continue;
                    }
                    //更新提现状态为上链中
                    withdraw.setStatus(WithdrawStatus.PENDING.getValue());
                    updateByRequiresNew(withdraw);

                    try {
                        String txid;
                        if (Integer.valueOf(1).compareTo(withdraw.getTransactionType()) == 0) {
                            log.info("提现ID:{} 合约转账 合约地址:{}", withdraw.getId(), withdraw.getContract());
                            Coin entity = new Coin();
                            entity.setAddress(withdraw.getContract());
                            Coin coin = contractService.selectOneByEntity(entity);
                            if (coin == null) {
                                log.error("提现ID：{} , 提现地址：{} {} 合约地址未配置",
                                        withdraw.getId(), withdraw.getAddress(), withdraw.getContract());
                                continue;
                            }

                            BigDecimal tokenBalance = chainService.getTokenBalance(hotWalletAddr, coin.getAddress());
                            if (tokenBalance.compareTo(withdraw.getAmount()) < 0) {
                                log.error("提现ID：{} , 热钱包：{} 提现金额{} 代币余额{} 余额不足",
                                        withdraw.getId(), hotWalletAddr,
                                        withdraw.getAmount().stripTrailingZeros().toPlainString(),
                                        tokenBalance.stripTrailingZeros().toPlainString());
                                withdraw.setStatus(WithdrawStatus.BALANCE_NOT_ENOUGH.getValue());
                                updateByRequiresNew(withdraw);
                                continue;
                            }

                            txid = chainService.transferToken(withdraw.getContract(), coin.getCoinDecimals(),
                                    withdraw.getAddress(), withdraw.getAmount());
                        } else if (Integer.valueOf(0).compareTo(withdraw.getTransactionType()) == 0) {
                            log.info("提现ID:{} 主链币转账", withdraw.getId());
                            BigDecimal balance = chainService.getBalance(hotWalletAddr);
                            if (balance.compareTo(withdraw.getAmount()) < 0) {
                                log.error("提现ID：{} , 热钱包：{} 提现金额{} 主链币余额{} 余额不足",
                                        withdraw.getId(), hotWalletAddr,
                                        withdraw.getAmount().stripTrailingZeros().toPlainString(),
                                        balance.stripTrailingZeros().toPlainString());
                                withdraw.setStatus(WithdrawStatus.BALANCE_NOT_ENOUGH.getValue());
                                updateByRequiresNew(withdraw);
                                continue;
                            }
                            txid = chainService.transfer(withdraw.getAddress(), withdraw.getAmount());
                        } else {
                            log.error("提现ID：{} , 提现地址：{} 交易类型错误: {}",
                                    withdraw.getId(), withdraw.getAddress(), withdraw.getTransactionType());
                            continue;
                        }

                        log.info("提现ID：{} , 提现地址：{} 上链成功 txid:{}", withdraw.getId(), withdraw.getAddress(), txid);
                        if (StringUtils.hasText(txid)) {
                            withdraw.setHash(txid);
                            withdraw.setStatus(WithdrawStatus.HASHED.getValue());
                            updateByRequiresNew(withdraw);
                        }
                    } catch (Exception e) {
                        log.error("提现ID：{} , 提现地址：{} 上链失败，UUID：{}",
                                withdraw.getId(), withdraw.getAddress(), MDC.get("uuid"), e);
                    } finally {
                        MDC.remove("uuid");
                    }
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
                        log.info("提现ID：{} , 提现地址：{} 开始通过钩子回推上链哈希", withdraw.getId(), withdraw.getAddress());
                        WithdrawHookRequests.PushReq pushReq = WithdrawHookRequests.PushReq.builder()
                                .bizId(withdraw.getBizId())
                                .withdrawId(withdraw.getId())
                                .hash(withdraw.getHash())
                                .address(withdraw.getAddress())
                                .amount(withdraw.getAmount())
                                .build();
                        boolean ok = withdrawLifecycleHook.onWithdrawHashed(currentChain, pushReq);
                        if (ok) {
                            withdraw.setStatus(WithdrawStatus.PUSHED.getValue());
                            updateById(withdraw);
                        } else {
                            log.warn("提现ID：{} , 提现地址：{} 回推未确认，将在下次周期重试", withdraw.getId(), withdraw.getAddress());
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
                        log.info("提现ID：{} , 提现地址：{} 开始执行撤销钩子回调", withdraw.getId(), withdraw.getAddress());
                        WithdrawHookRequests.CancelReq cancelReq = WithdrawHookRequests.CancelReq.builder()
                                .id(withdraw.getBizId())
                                .withdrawId(withdraw.getId())
                                .reason("CANCELLED_BY_WALLET")
                                .build();
                        boolean ok = withdrawLifecycleHook.onWithdrawCancelled(currentChain, cancelReq);
                        if (ok) {
                            withdraw.setStatus(WithdrawStatus.CANCEL.getValue());
                            updateById(withdraw);
                        } else {
                            log.warn("提现ID：{} , 提现地址：{} 撤销回调未确认，将在下次周期重试", withdraw.getId(), withdraw.getAddress());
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

    //bizId对应的业务是否存在
    public boolean isExistBizId(Long bizId) {
        LambdaQueryWrapper<Withdraw> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Withdraw::getBizId, bizId).eq(Withdraw::getChainType, chainService.getChain());
        return count(queryWrapper) > 0;
    }
}
