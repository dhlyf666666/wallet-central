package com.dhlyf.walletservice.service.impl;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dhlyf.walletdao.mybatis.orm.Address;
import com.dhlyf.walletdao.mybatis.orm.Coin;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.AddressService;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.ContractService;
import com.dhlyf.walletservice.service.TronJobService;
import com.dhlyf.walletsupport.utils.RedisUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.List;

@Service
@Slf4j
public class TronJobServiceImpl implements TronJobService {

    @Autowired
    private KafkaProducer kafkaProducer;
    @Autowired
    private ContractService contractService;
    @Autowired
    private AddressService addressService;
    @Autowired
    private RedisKey redisKey;
    @Autowired
    private Topic topic;
    @Autowired
    private ChainService chainService;

    /** 区块安全确认延迟块数（测试网/本地节点可设为 0，主网建议 12~19） */
    @Value("${wallet.confirm-blocks:0}")
    private long confirmBlocks;

    @EventListener(ContextRefreshedEvent.class)
    public void init() {
        try {
            initBlock();
        } catch (Exception e) {
            log.warn("初始化最新区块高度暂不可用（等待节点就绪）: {}", e.getMessage());
        }
        initContract();
        initAddress();
    }

    //初始化块高
    public void initBlock() {
        Object latestNumber = RedisUtil.get(redisKey.getRedisLastetNumber());
        if (latestNumber == null) {
            long nowBlock = chainService.getNowBlockNumber();
            RedisUtil.set(redisKey.getRedisLastetNumber(), nowBlock);
        }
    }

    //增量同步数据库地址到 Redis（兼容大小写，支持运行期新增地址实时生效）
    public void initAddress() {
        Object latestIdRedis = RedisUtil.get(redisKey.getRedisLastetId());
        long latestId = 1L;
        if (latestIdRedis == null) {
            RedisUtil.set(redisKey.getRedisLastetId(), latestId);
        } else {
            latestId = parseLong(latestIdRedis, 1L);
        }

        List<Address> list = addressService.queryByIdGreaterThanOrEqual(latestId);
        if (!CollectionUtils.isEmpty(list)) {
            for (Address address : list) {
                String addr = address.getAddress();
                address.setPrivateKey(null);
                String json = JSONObject.toJSONString(address);
                RedisUtil.set(redisKey.getRedisAddressPrefix() + addr, json);
                RedisUtil.set(redisKey.getRedisAddressPrefix() + addr.toLowerCase(), json);
                RedisUtil.set(redisKey.getRedisAddressPrefix() + addr.toUpperCase(), json);
                RedisUtil.set(redisKey.getRedisLastetId(), address.getId() + 1);
            }
        }
    }

    //同步合约币种配置到 Redis（兼容大小写）
    public void initContract() {
        LambdaQueryWrapper<Coin> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Coin::getChainType, chainService.getChain());
        List<Coin> list = contractService.list(queryWrapper);
        if (!CollectionUtils.isEmpty(list)) {
            for (Coin contract : list) {
                log.debug("加载币种 {} 合约 {}", contract.getCoinName(), contract.getAddress());
                String addr = contract.getAddress();
                String json = JSONObject.toJSONString(contract);
                RedisUtil.set(redisKey.getRedisContractPrefix() + addr, json);
                RedisUtil.set(redisKey.getRedisContractPrefix() + addr.toLowerCase(), json);
                RedisUtil.set(redisKey.getRedisContractPrefix() + addr.toUpperCase(), json);
            }
        }
    }

    @Override
    public void scanBlock() {
        // 每次扫块前增量同步新增充值地址与币种合约
        initAddress();
        initContract();

        long latestNumber = chainService.getNowBlockNumber();
        Object rawRedisNum = RedisUtil.get(redisKey.getRedisLastetNumber());
        long redisLatestNumber = parseLong(rawRedisNum, latestNumber);
        if (rawRedisNum == null) {
            RedisUtil.set(redisKey.getRedisLastetNumber(), redisLatestNumber);
        }

        log.info("链上最新块高：{}，已扫块高：{}，确认延迟配置：{}", latestNumber, redisLatestNumber, confirmBlocks);
        while (latestNumber - confirmBlocks > redisLatestNumber) {
            long nextBlock = redisLatestNumber + 1;
            log.info("投递待扫块高到 Kafka：{}", nextBlock);
            kafkaProducer.sendMessage(topic.getBlockNumber(), String.valueOf(nextBlock));
            RedisUtil.set(redisKey.getRedisLastetNumber(), nextBlock);
            redisLatestNumber = nextBlock;
        }
    }

    private static long parseLong(Object obj, long defaultVal) {
        if (obj == null) {
            return defaultVal;
        }
        if (obj instanceof Number num) {
            return num.longValue();
        }
        try {
            return Long.parseLong(obj.toString());
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }
}
