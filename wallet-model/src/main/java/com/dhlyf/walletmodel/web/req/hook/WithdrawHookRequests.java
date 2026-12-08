package com.dhlyf.walletmodel.web.req.hook;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 提现拉取、上链哈希回推、撤销回调请求体集合
 */
public final class WithdrawHookRequests {

    private WithdrawHookRequests() {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PullReq {
        /** 已拉取的最大上游业务ID（增量游标） */
        private Long lastId;
        /** 单批最大拉取条数 */
        private Integer limit;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PushReq {
        /** 上游业务提现单ID */
        private Long bizId;
        /** 钱包提现记录ID */
        private Long withdrawId;
        /** 链上交易哈希 */
        private String hash;
        /** 目标地址 */
        private String address;
        /** 金额 */
        private BigDecimal amount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CancelReq {
        /** 上游业务提现单ID */
        private Long id;
        /** 钱包提现记录ID */
        private Long withdrawId;
        /** 原因说明 */
        private String reason;
    }
}
