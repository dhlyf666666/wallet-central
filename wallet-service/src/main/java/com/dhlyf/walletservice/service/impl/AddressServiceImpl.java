package com.dhlyf.walletservice.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.dhlyf.walletdao.mybatis.mapper.AddressMapper;
import com.dhlyf.walletdao.mybatis.orm.Address;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@Slf4j
public class AddressServiceImpl extends ServiceImpl<AddressMapper, Address> implements AddressService {

    @Autowired
    @org.springframework.context.annotation.Lazy
    private ChainService chainService;

    @Override
    public List<Address> queryByIdGreaterThanOrEqual(long lastetId) {
        LambdaQueryWrapper<Address> queryWrapper = Wrappers.lambdaQuery();
        queryWrapper.select(Address::getId, Address::getAddress, Address::getHdPath,
                        Address::getKeyFingerprint, Address::getChainType, Address::getCtime, Address::getMtime)
                .ge(Address::getId, lastetId)
                .eq(Address::getChainType, chainService.getChain());
        return baseMapper.selectList(queryWrapper);
    }

    @Override
    public boolean isExist(String address) {
        LambdaQueryWrapper<Address> queryWrapper = Wrappers.lambdaQuery();
        queryWrapper.eq(Address::getAddress, address).eq(Address::getChainType, chainService.getChain());
        return baseMapper.selectCount(queryWrapper) > 0;
    }

    public Address getByAddress(String address) {
        LambdaQueryWrapper<Address> queryWrapper = Wrappers.lambdaQuery();
        queryWrapper.eq(Address::getAddress, address)
                .eq(Address::getChainType, chainService.getChain())
                .last("LIMIT 1");
        return baseMapper.selectOne(queryWrapper);
    }
}
