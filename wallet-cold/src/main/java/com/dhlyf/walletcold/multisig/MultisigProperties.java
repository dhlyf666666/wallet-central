package com.dhlyf.walletcold.multisig;

import com.dhlyf.walletmodel.common.Chain;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多签与门限托管配置中心（支持配置文件、环境变量以及运行期管理员 API 动态调整）：
 * prefix = cold.multisig
 */
@Data
@Component
@ConfigurationProperties(prefix = "cold.multisig")
public class MultisigProperties {

    /** 全局默认托管签名模式：SINGLE | POLICY_QUORUM | ONCHAIN_MULTISIG | TSS_MPC */
    private volatile SigningCustodyMode mode = SigningCustodyMode.SINGLE;

    /** 按公链单独指定签名模式，例如 TRX=ONCHAIN_MULTISIG, ETH=TSS_MPC, SOL=POLICY_QUORUM */
    private Map<String, SigningCustodyMode> chainModes = new ConcurrentHashMap<>();

    /** 多签 / 门限阈值 M (至少需要 M 个参与方/审批人，要求 1 <= threshold <= totalSigners) */
    private volatile int threshold = 2;

    /** 总参与方 / 分片数 N (例如 2-of-3, 3-of-5) */
    private volatile int totalSigners = 3;

    /**
     * POLICY_QUORUM 触发金额阈值（以最小单位或主币数量计；默认 0 表示该模式下所有出金/归集均需 M-of-N 审批）。
     */
    private volatile BigDecimal quorumMinAmount = BigDecimal.ZERO;

    /**
     * 预注册风控审批员 Ed25519 公钥表 (approverId -> 64位Hex公钥)
     */
    private Map<String, String> approvers = new ConcurrentHashMap<>();

    /**
     * EVM Safe 多签合约地址表 (CHAIN -> Safe 合约地址，可选；未配置时输出完整 EIP-712 SafeTx 聚合多签报文或直接多签执行数据)
     */
    private Map<String, String> safeContracts = new ConcurrentHashMap<>();

    /**
     * TSS_MPC 分片独立加密存储目录（每个分片各自独立加密保存，不合并完整私钥）
     */
    private String mpcShardDir = System.getProperty("user.home") + "/.wallet-central/cold-vault/mpc-shards";

    /**
     * 可选：分布式远程 MPC 协同签名节点 URL 列表（配置后向远程分片节点发起两轮协同签名）
     */
    private List<String> mpcRemotePeers = Collections.emptyList();

    public SigningCustodyMode resolveMode(Chain chain) {
        if (chain != null && chainModes != null) {
            SigningCustodyMode specific = chainModes.get(chain.name());
            if (specific == null) {
                specific = chainModes.get(chain.name().toLowerCase());
            }
            if (specific != null) {
                return specific;
            }
        }
        return mode != null ? mode : SigningCustodyMode.SINGLE;
    }

    public void validateAndUpdate(SigningCustodyMode newGlobalMode,
                                  Map<String, SigningCustodyMode> newChainModes,
                                  Integer newThreshold,
                                  Integer newTotalSigners) {
        int m = newThreshold != null ? newThreshold : this.threshold;
        int n = newTotalSigners != null ? newTotalSigners : this.totalSigners;
        if (m < 1 || n < 1 || m > n || n > 16) {
            throw new IllegalArgumentException("Invalid M-of-N threshold parameters: " + m + "-of-" + n);
        }
        this.threshold = m;
        this.totalSigners = n;
        if (newGlobalMode != null) {
            this.mode = newGlobalMode;
        }
        if (newChainModes != null) {
            this.chainModes.clear();
            for (Map.Entry<String, SigningCustodyMode> e : newChainModes.entrySet()) {
                Chain c = Chain.valueOf(e.getKey().trim().toUpperCase());
                this.chainModes.put(c.name(), e.getValue());
            }
        }
    }

    public Map<String, SigningCustodyMode> snapshotEffectiveChainModes() {
        Map<String, SigningCustodyMode> out = new LinkedHashMap<>();
        for (Chain c : Chain.values()) {
            out.put(c.name(), resolveMode(c));
        }
        return out;
    }
}
