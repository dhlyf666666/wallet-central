package com.dhlyf.walletevm.config;

import com.dhlyf.walletevm.mq.ConfigurableEvmTopicConsumer;
import com.dhlyf.walletevm.service.ConfigurableEvmChainService;
import com.dhlyf.walletmodel.common.RedisKey;
import com.dhlyf.walletservice.mq.KafkaProducer;
import com.dhlyf.walletservice.mq.Topic;
import com.dhlyf.walletservice.service.*;
import com.dhlyf.walletsupport.mq.DynamicKafkaListenerService;
import com.dhlyf.walletsupport.utils.RedissonUtil;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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
 * 通用 EVM 公链自动装配（当配置了 evm.wallet.chain 时激活）
 */
@Configuration
@ConditionalOnProperty(prefix = "evm.wallet", name = "chain")
@EnableConfigurationProperties(EvmWalletProperties.class)
@EnableScheduling
@Slf4j
public class EvmWalletAutoConfiguration {

    @Bean
    public RedisKey evmRedisKey(EvmWalletProperties props) {
        String p = props.slug() + "_";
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
    public Topic evmTopic(EvmWalletProperties props) {
        String p = props.slug() + "_";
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
    public ConfigurableEvmChainService evmChainService(EvmWalletProperties props,
                                                       ContractService contractService,
                                                       FeeTransferService feeTransferService) {
        return new ConfigurableEvmChainService(props, contractService, feeTransferService);
    }

    @Bean
    public ChainTopicConsumerService evmChainTopicConsumer(EvmWalletProperties props,
                                                           ConfigurableEvmChainService chainService,
                                                           KafkaProducer kafkaProducer,
                                                           Topic topic,
                                                           RedisKey redisKey,
                                                           ContractService contractService,
                                                           AddressService addressService) {
        return new ConfigurableEvmTopicConsumer(
                props, chainService, kafkaProducer, topic, redisKey, contractService, addressService
        );
    }

    @Bean
    public EvmKafkaBootstrap evmKafkaBootstrap(EvmWalletProperties props,
                                               DynamicKafkaListenerService listenerService,
                                               Topic topic,
                                               ChainTopicConsumerService chainTopicConsumer,
                                               DepositTopicConsumerService depositTopicConsumer) {
        return new EvmKafkaBootstrap(props, listenerService, topic, chainTopicConsumer, depositTopicConsumer);
    }

    @Bean
    public EvmJobRunner evmJobRunner(EvmWalletProperties props,
                                     TronJobService jobService,
                                     CollectService collectService,
                                     WithdrawService withdrawService,
                                     NotifyService notifyService) {
        return new EvmJobRunner(props, jobService, collectService, withdrawService, notifyService);
    }

    @RequiredArgsConstructor
    public static class EvmKafkaBootstrap {
        private final EvmWalletProperties props;
        private final DynamicKafkaListenerService listenerService;
        private final Topic topic;
        private final ChainTopicConsumerService chainTopicConsumer;
        private final DepositTopicConsumerService depositTopicConsumer;

        @PostConstruct
        public void start() {
            String group = props.slug() + "-group";
            Map<String, Pair<String, MessageListener<String, String>>> topicGroups = new HashMap<>();
            topicGroups.put(topic.getBlockNumber(), Pair.of(group, chainTopicConsumer::Topic_BLOCK_NUMBER));
            topicGroups.put(topic.getDeposit(), Pair.of(group, depositTopicConsumer::Topic_DEPOSIT));
            topicGroups.put(topic.getTx(), Pair.of(group, chainTopicConsumer::Topic_TX));
            listenerService.startListeners(topicGroups);
        }
    }

    @RequiredArgsConstructor
    public static class EvmJobRunner {
        private final EvmWalletProperties props;
        private final TronJobService jobService;
        private final CollectService collectService;
        private final WithdrawService withdrawService;
        private final NotifyService notifyService;

        private String lockKey(String action) {
            return props.getChain().name() + "Job." + action;
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void scanBlock() {
            RedissonUtil.withLock(lockKey("scanBlock"), () -> {
                jobService.scanBlock();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void pullWithdraw() {
            RedissonUtil.withLock(lockKey("pullWithdraw"), () -> {
                withdrawService.pullWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void handleWithdraw() {
            RedissonUtil.withLock(lockKey("handleWithdraw"), () -> {
                withdrawService.handleWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void pushWithdraw() {
            RedissonUtil.withLock(lockKey("pushWithdraw"), () -> {
                withdrawService.pushWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void cancelWithdraw() {
            RedissonUtil.withLock(lockKey("cancelWithdraw"), () -> {
                withdrawService.cancelWithdraw();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.rate-ms:15000}")
        public void notifyTask() {
            RedissonUtil.withLock(lockKey("notifyTask"), () -> {
                notifyService.notifyTask();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedRateString = "${wallet.job.collect-rate-ms:1800000}")
        public void collectDeposit() {
            RedissonUtil.withLock(lockKey("collectDeposit"), () -> {
                collectService.collectAccount();
                return null;
            }, 10, 10, TimeUnit.SECONDS);
        }
    }
}
