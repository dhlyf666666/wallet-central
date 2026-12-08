package com.dhlyf.walletservice.hook;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 业务钩子自动装配：允许第三方直接定义自定义 {@link DepositArrivalHook} 或 {@link WithdrawLifecycleHook} Bean 覆盖默认实现
 */
@Configuration
@EnableConfigurationProperties(WalletHookProperties.class)
public class WalletHookAutoConfig {

    @Bean
    @ConditionalOnMissingBean(DepositArrivalHook.class)
    public DepositArrivalHook depositArrivalHook(WalletHookProperties properties, Environment environment) {
        return new DefaultDepositArrivalHook(properties, environment);
    }

    @Bean
    @ConditionalOnMissingBean(WithdrawLifecycleHook.class)
    public WithdrawLifecycleHook withdrawLifecycleHook(WalletHookProperties properties, Environment environment) {
        return new DefaultWithdrawLifecycleHook(properties, environment);
    }
}
