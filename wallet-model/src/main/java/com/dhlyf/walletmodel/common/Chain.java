package com.dhlyf.walletmodel.common;

/**
 * 平台支持的公链枚举
 */
public enum Chain {
    BTC("BTC", 8, 0L),
    ETH("ETH", 18, 1L),
    BNB("BNB", 18, 56L),
    TRX("TRX", 6, 0L),
    SOL("SOL", 9, 0L),
    SUI("SUI", 9, 0L),
    APT("APT", 8, 0L),
    TON("TON", 9, 0L),
    XRP("XRP", 6, 0L),
    LTC("LTC", 8, 0L),
    DOGE("DOGE", 8, 0L),
    POLYGON("POL", 18, 137L),
    ARB("ETH", 18, 42161L),
    OP("ETH", 18, 10L),
    BASE("ETH", 18, 8453L),
    AVAX("AVAX", 18, 43114L),
    FIL("FIL", 18, 0L),
    ALEO("ALEO", 6, 0L);

    private final String mainSymbol;
    private final int mainDecimals;
    private final long defaultEvmChainId;

    Chain(String mainSymbol, int mainDecimals, long defaultEvmChainId) {
        this.mainSymbol = mainSymbol;
        this.mainDecimals = mainDecimals;
        this.defaultEvmChainId = defaultEvmChainId;
    }

    public String getMainSymbol() {
        return mainSymbol;
    }

    public int getMainDecimals() {
        return mainDecimals;
    }

    public long getDefaultEvmChainId() {
        return defaultEvmChainId;
    }
}
