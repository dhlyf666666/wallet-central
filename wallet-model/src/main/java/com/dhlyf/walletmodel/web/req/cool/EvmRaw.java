package com.dhlyf.walletmodel.web.req.cool;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.math.BigInteger;

/**
 * 通用 EVM 系（ETH / BSC / Polygon / Arbitrum / Optimism / Base / Avalanche）冷钱包待签交易参数
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvmRaw {

    /** 签名发起方公开地址（冷钱包根据该地址在 Keystore V3 内定位 HD 派生路径，私钥永不跨网传输） */
    private String fromAddress;
    private String toAddress;
    private String contractAddress;
    private BigInteger value;
    private String data;
    private BigInteger gasPrice;
    private BigInteger gasLimit;
    private BigInteger nonce;
    /** 0 - 原生主链币转账，1 - ERC-20 代币转账 */
    private Integer type;
    /** 可选显式指定 EIP-155 Chain ID */
    private Long chainId;
}
