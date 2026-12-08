package com.dhlyf.walletfil.model.fil;

import lombok.Data;
import lombok.ToString;

@Data
public class FilRaw {
    @ToString.Exclude
    private String privateKey;
    private String data;
}
