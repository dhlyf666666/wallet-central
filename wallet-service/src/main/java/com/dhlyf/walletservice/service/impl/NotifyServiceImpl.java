package com.dhlyf.walletservice.service.impl;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.dhlyf.walletdao.mybatis.mapper.NotifyMapper;
import com.dhlyf.walletdao.mybatis.orm.Notify;
import com.dhlyf.walletservice.hook.DepositArrivalHook;
import com.dhlyf.walletservice.service.ChainService;
import com.dhlyf.walletservice.service.NotifyService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.List;

@Service
@Slf4j
public class NotifyServiceImpl extends ServiceImpl<NotifyMapper, Notify> implements NotifyService {

    @Autowired
    private ChainService chainService;

    @Autowired
    private DepositArrivalHook depositArrivalHook;

    @Override
    public void notifyTask() {
        List<Notify> waitNotifyTask = queryWaitNotifyTask();
        if (!CollectionUtils.isEmpty(waitNotifyTask)) {
            for (Notify notify : waitNotifyTask) {
                int currentErrors = notify.getErrorCount() == null ? 0 : notify.getErrorCount();
                log.info("开始处理到账通知钩子:{} 已失败次数:{}", JSONObject.toJSONString(notify), currentErrors);
                // 错误次数大于等于10次，标记为异常终止
                if (currentErrors >= 10) {
                    notify.setStatus(3);
                    updateById(notify);
                    continue;
                }

                DepositArrivalHook.HookDeliveryResult result = depositArrivalHook.deliver(notify);
                if (result.success()) {
                    notify.setStatus(1);
                    notify.setMessage(result.message());
                    updateById(notify);
                } else {
                    notify.setStatus(2);
                    notify.setMessage(result.message());
                    notify.setErrorCount(currentErrors + 1);
                    updateById(notify);
                }
            }
        }
    }

    //查询待通知任务
    public List<Notify> queryWaitNotifyTask() {
        LambdaQueryWrapper<Notify> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.in(Notify::getStatus, 0, 2).eq(Notify::getChainType, chainService.getChain());
        return baseMapper.selectList(queryWrapper);
    }
}
