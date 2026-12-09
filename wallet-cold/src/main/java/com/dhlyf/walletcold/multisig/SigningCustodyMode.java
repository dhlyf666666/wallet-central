package com.dhlyf.walletcold.multisig;

/**
 * 冷钱包可插拔签名与托管模式（支持全局默认配置及按公链独立覆盖）：
 * - SINGLE:           Keystore V3 + BIP-32/SLIP-0010 单签模式（默认）
 * - POLICY_QUORUM:    冷钱包层 Shamir 分片金库 + 全 18 链 M-of-N 离线风控审批员 Ed25519 协签放行（零额外链上 Gas）
 * - ONCHAIN_MULTISIG: 链上原生 / 智能合约多签模式（EVM Safe EIP-712、TRON 原生多签权限、BTC/LTC/DOGE P2SH OP_CHECKMULTISIG、SUI/APT/XRP 原生多签）
 * - TSS_MPC:          (t, n) 密码学门限签名模式（Threshold secp256k1 ECDSA & Threshold Ed25519 FROST，完整私钥在磁盘与签名全过程均不出现）
 */
public enum SigningCustodyMode {
    SINGLE,
    POLICY_QUORUM,
    ONCHAIN_MULTISIG,
    TSS_MPC
}
