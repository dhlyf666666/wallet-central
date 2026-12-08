package com.dhlyf.walletservice.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.dhlyf.walletdao.mybatis.mapper.ContractMapper;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CoinType;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.ContractService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class ContractServiceImpl extends ServiceImpl<ContractMapper, Coin> implements ContractService {

    @Autowired
    @org.springframework.context.annotation.Lazy
    private ChainService chainService;

    @Override
    public Coin selectOneByEntity(Coin entity) {
        QueryWrapper<Coin> wrapper = new QueryWrapper<>();
        if (entity.getChainType() == null || entity.getChainType().isBlank()) {
            entity.setChainType(chainService.getChain());
        }
        wrapper.setEntity(entity);
        wrapper.last("LIMIT 1");
        return baseMapper.selectOne(wrapper);
    }

    @Override
    public boolean isExist(String address) {
        QueryWrapper<Coin> wrapper = new QueryWrapper<>();
        wrapper.eq("address", address).eq("chain_type", chainService.getChain());
        return baseMapper.selectCount(wrapper) > 0;
    }

    @Override
    public Coin getByAddress(String address) {
        QueryWrapper<Coin> wrapper = new QueryWrapper<>();
        wrapper.eq("address", address).eq("chain_type", chainService.getChain()).last("LIMIT 1");
        return baseMapper.selectOne(wrapper);
    }

    @Override
    public Coin getByType(CoinType type, Chain chain) {
        QueryWrapper<Coin> wrapper = new QueryWrapper<>();
        wrapper.eq("type", type.name()).eq("chain_type", chain.name()).last("LIMIT 1");
        return baseMapper.selectOne(wrapper);
    }
}
