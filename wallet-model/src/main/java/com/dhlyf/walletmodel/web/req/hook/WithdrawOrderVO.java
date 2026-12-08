package com.dhlyf.walletmodel.web.req.hook;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 提现拉取单据 VO（替代原 com.dhlfy.financerpcclient.WithdrawVO）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WithdrawOrderVO {

    /** 上游业务系统提现单唯一ID（对应 withdraw.biz_id） */
    private Long id;

    /** 主链类型（如 ETH / TRX / BTC / BNB / FIL / ALEO） */
    private String chainType;

    /** 交易类型：0-主链币交易，1-代币交易 */
    private Integer transactionType;

    /** 提现目标地址 */
    private String address;

    /** 实际出金金额 */
    private BigDecimal realMoney;

    /** 代币合约地址（主链币可为空或 "0"） */
    private String contractAddress;
}
