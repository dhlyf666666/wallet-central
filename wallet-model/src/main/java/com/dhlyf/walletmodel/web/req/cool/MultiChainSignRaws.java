package com.dhlyf.walletmodel.web.req.cool;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * Sui / Aptos / TON / XRP / UTXO (LTC, DOGE) 多链冷钱包待签交易参数集合
 */
public final class MultiChainSignRaws {

    private MultiChainSignRaws() {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SuiRaw {
        @ToString.Exclude
        private String privateKey;
        /** Sui RPC 构建出的未签名 BCS TransactionData (Base64) */
        private String txBytesBase64;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AptRaw {
        @ToString.Exclude
        private String privateKey;
        /** Aptos encode_submission 返回的待签字节 (0x Hex) */
        private String signingMessageHex;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TonRaw {
        @ToString.Exclude
        private String privateKey;
        private String fromAddress;
        private String toAddress;
        /** 纳吨金额 (1 TON = 10^9 nanoton) */
        private Long nanoAmount;
        private Long seqno;
        private Long validUntil;
        /** 可选：预序列化的待签 Cell Hash (Base64) */
        private String cellHashBase64;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class XrpRaw {
        @ToString.Exclude
        private String privateKey;
        private String fromAddress;
        private String toAddress;
        /** 1 XRP = 1,000,000 drops */
        private Long amountDrops;
        private Long feeDrops;
        private Long sequence;
        private Long lastLedgerSequence;
        private Long destinationTag;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UtxoRaw {
        private String chain;
        @ToString.Exclude
        private String privateKey;
        private String fromAddress;
        private String toAddress;
        /** 最小单位聪 (1 LTC/DOGE = 10^8 satoshis/koinus) */
        private Long amountSat;
        private Long feeSat;
        /** JSON 序列化的未花费输出列表 */
        private String utxosJson;
        /** 可选：节点 createrawtransaction 生成的未签名原始交易 Hex */
        private String unsignedRawHex;
    }
}
