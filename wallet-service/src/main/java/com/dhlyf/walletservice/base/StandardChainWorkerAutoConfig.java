package com.dhlyf.walletservice.base;

import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.*;
import com.dhlyf.walletsupport.mq.DynamicKafkaListenerService;
import com.dhlyf.walletsupport.utils.RedissonUtil;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.util.Pair;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 标准公链 Worker 自动引导配置（当开启 wallet.worker.auto-bootstrap=true 时，自动注册 RedisKey、Kafka Topic、消费容器与定时调度）
 */
@Configuration
@ConditionalOnProperty(name = "wallet.worker.auto-bootstrap", havingValue = "true")
@EnableScheduling
public class StandardChainWorkerAutoConfig {

    @Bean
    @ConditionalOnMissingBean(RedisKey.class)
    public RedisKey standardRedisKey(ChainService chainService) {
        String p = chainService.getChain().toLowerCase() + "_";
        return new RedisKey() {
            @Override
            public String getRedisAddressPrefix() {
                return p + "address_";
            }

            @Override
            public String getRedisContractPrefix() {
                return p + "contract_";
            }

            @Override
            public String getRedisMerchantIdPrefix() {
                return p + "merchant_";
            }

            @Override
            public String getRedisLastetNumber() {
                return p + "lastet_block_number";
            }

            @Override
            public String getRedisLastetId() {
                return p + "lastet_address_id";
            }

            @Override
            public String getRedisHashPrefix() {
                return p + "hash_";
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(Topic.class)
    public Topic standardTopic(ChainService chainService) {
        String p = chainService.getChain().toLowerCase() + "_";
        return new Topic() {
            @Override
            public String getBlockNumber() {
                return p + "block_number";
            }

            @Override
            public String getBlockTx() {
                return p + "block_tx";
            }

            @Override
            public String getDeposit() {
                return p + "deposit";
            }

            @Override
            public String getTx() {
                return p + "tx";
            }
        };
    }

    @Bean
    public StandardKafkaStarter standardKafkaStarter(ChainService chainService,
                                                     DynamicKafkaListenerService listenerService,
                                                     Topic topic,
                                                     ChainTopicConsumerService chainTopicConsumer,
                                                     DepositTopicConsumerService depositTopicConsumer) {
        return new StandardKafkaStarter(chainService, listenerService, topic, chainTopicConsumer, depositTopicConsumer);
    }

    @Bean
    public StandardChainScheduler standardChainScheduler(ChainService chainService,
                                                         TronJobService jobService,
                                                         CollectService collectService,
                                                         WithdrawService withdrawService,
                                                         NotifyService notifyService) {
        return new StandardChainScheduler(chainService, jobService, collectService, withdrawService, notifyService);
    }

    @RequiredArgsConstructor
    public static class StandardKafkaStarter {
        private final ChainService chainService;
        private final DynamicKafkaListenerService listenerService;
        private final Topic topic;
        private final ChainTopicConsumerService chainTopicConsumer;
        private final DepositTopicConsumerService depositTopicConsumer;

        @PostConstruct
        public void init() {
            String group = chainService.getChain().toLowerCase() + "-group";
            Map<String, Pair<String, MessageListener<String, String>>> topicGroups = new HashMap<>();
            topicGroups.put(topic.getBlockNumber(), Pair.of(group, chainTopicConsumer::Topic_BLOCK_NUMBER));
            topicGroups.put(topic.getDeposit(), Pair.of(group, depositTopicConsumer::Topic_DEPOSIT));
            topicGroups.put(topic.getTx(), Pair.of(group, chainTopicConsumer::Topic_TX));
            listenerService.startListeners(topicGroups);
        }
    }

    @RequiredArgsConstructor
    public static class StandardChainScheduler {
        private final ChainService chainService;
        private final TronJobService jobService;
        private final CollectService collectService;
        private final WithdrawService withdrawService;
        private final NotifyService notifyService;

        private String lock(String name) {
            return chainService.getChain() + "Job." + name;
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void scanBlock() {
            RedissonUtil.withLock(lock("scanBlock"), () -> {
                jobService.scanBlock();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void pullWithdraw() {
            RedissonUtil.withLock(lock("pullWithdraw"), () -> {
                withdrawService.pullWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void handleWithdraw() {
            RedissonUtil.withLock(lock("handleWithdraw"), () -> {
                withdrawService.handleWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void pushWithdraw() {
            RedissonUtil.withLock(lock("pushWithdraw"), () -> {
                withdrawService.pushWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void cancelWithdraw() {
            RedissonUtil.withLock(lock("cancelWithdraw"), () -> {
                withdrawService.cancelWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void notifyTask() {
            RedissonUtil.withLock(lock("notifyTask"), () -> {
                notifyService.notifyTask();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.collect-rate-ms:1800000}")
        public void collectDeposit() {
            RedissonUtil.withLock(lock("collectDeposit"), () -> {
                collectService.collectAccount();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }
    }
}
