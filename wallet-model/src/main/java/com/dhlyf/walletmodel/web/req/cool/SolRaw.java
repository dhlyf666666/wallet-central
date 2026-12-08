package com.dhlyf.walletmodel.web.req.cool;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * Solana（原生 SOL 与 SPL Token）冷钱包待签交易参数
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SolRaw {

    @ToString.Exclude
    private String privateKey;
    private String fromAddress;
    private String toAddress;
    /** 最小单位金额（SOL 为 lamports；SPL Token 为 raw amount） */
    private Long amount;
    /** 链上最新区块哈希（Base58） */
    private String recentBlockhash;
    /** 0 - 原生 SOL，1 - SPL Token */
    private Integer type;
    /** SPL Token Mint 地址（type=1 时必填） */
    private String mintAddress;
    /** 发送方关联代币账户 ATA（type=1 时必填） */
    private String sourceTokenAccount;
    /** 接收方关联代币账户 ATA（type=1 时必填） */
    private String destTokenAccount;
    /** SPL Token 精度 */
    private Integer decimals;
}
