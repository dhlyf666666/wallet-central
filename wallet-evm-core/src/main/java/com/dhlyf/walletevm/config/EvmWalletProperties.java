package com.dhlyf.walletevm.config;

import com.dhlyf.walletmodel.common.Chain;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 通用 EVM 兼容公链（Polygon / Arbitrum / Optimism / Base / Avalanche 等）配置属性
 */
@Data
@ConfigurationProperties(prefix = "evm.wallet")
public class EvmWalletProperties {

    /** 公链枚举标识，如 POLYGON / ARB / OP / BASE / AVAX */
    private Chain chain;

    /** EIP-155 Chain ID（未显式配置时取 Chain 枚举默认值） */
    private Long chainId;

    /** 节点 JSON-RPC 地址 */
    private String rpcAddress;

    /** 热钱包出金地址 */
    private String hotWalletAddress;

    /** 热钱包出金私钥（支持 AES:... 密文或 Hex） */
    private String hotWalletPrivateKey;

    /** 冷钱包签名路径，例如 /sign/polygon */
    private String signPath;

    public long resolvedChainId() {
        if (chainId != null && chainId > 0) {
            return chainId;
        }
        return chain != null ? chain.getDefaultEvmChainId() : 1L;
    }

    public String resolvedSignPath() {
        if (signPath != null && !signPath.isBlank()) {
            return signPath.startsWith("/") ? signPath : ("/" + signPath);
        }
        return "/sign/" + (chain != null ? chain.name().toLowerCase() : "evm");
    }

    public String slug() {
        return chain.name().toLowerCase();
    }
}
