package com.dhlyf.walletbsc.util;

import lombok.Data;
import lombok.ToString;

import java.math.BigInteger;

@Data
public class EthRaw {

    private String fromAddress;
    private String toAddress;
    private String contractAddress;
    private BigInteger value;
    private String data;
    private BigInteger gasPrice;
    private BigInteger gasLimit;
    private BigInteger nonce;
    private Integer type;

}
