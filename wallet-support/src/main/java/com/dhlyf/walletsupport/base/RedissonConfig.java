package com.dhlyf.walletsupport.base;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.ClusterServersConfig;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

@Configuration
public class RedissonConfig {

    @Autowired
    private Environment env;

    @Bean
    @ConditionalOnProperty(name = "spring.data.redis.cluster.nodes")
    public RedissonClient redissonConnectionFactoryCluster() {
        String clusterNodes = env.getProperty("spring.data.redis.cluster.nodes");
        String password = env.getProperty("spring.data.redis.password");
        if (clusterNodes != null && !clusterNodes.isEmpty()) {
            String[] nodes = clusterNodes.split(",");
            for (int i = 0; i < nodes.length; i++) {
                nodes[i] = "redis://" + nodes[i].trim();
            }

            Config config = new Config();
            ClusterServersConfig clusterConfig = config.useClusterServers().addNodeAddress(nodes);
            if (StringUtils.hasText(password)) {
                clusterConfig.setPassword(password);
            }
            return Redisson.create(config);
        }
        return null;
    }

    @Bean
    @ConditionalOnProperty(name = "spring.data.redis.host")
    public RedissonClient redissonConnectionFactory() {
        String host = env.getProperty("spring.data.redis.host", "localhost");
        int port = env.getProperty("spring.data.redis.port", Integer.class, 6379);
        String password = env.getProperty("spring.data.redis.password");

        Config config = new Config();
        String redisUrl = "redis://" + host + ":" + port;
        SingleServerConfig singleConfig = config.useSingleServer().setAddress(redisUrl);
        if (StringUtils.hasText(password)) {
            singleConfig.setPassword(password);
        }

        return Redisson.create(config);
    }
}
