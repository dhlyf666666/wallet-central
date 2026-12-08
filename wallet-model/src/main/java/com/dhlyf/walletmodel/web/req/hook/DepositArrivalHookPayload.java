package com.dhlyf.walletmodel.web.req.hook;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 充值到账钩子载荷（替代原 com.dhlfy.financerpcclient.DepositRechargeReq）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DepositArrivalHookPayload {

    /** 钱包侧充值记录ID */
    private Long depositId;

    /** 主链类型 */
    private String chainType;

    /** 币种符号 */
    private String symbol;

    /** 交易类型：0-主链币，1-合约代币 */
    private Integer transactionType;

    /** 来源地址 */
    private String fromAddress;

    /** 用户充值地址 */
    private String address;

    /** 到账数量 */
    private BigDecimal amount;

    /** 合约地址（主链币为 "0"） */
    private String contractAddress;

    /** 链上交易哈希 */
    private String txid;

    /** 区块高度 */
    private Long blockHeight;
}
