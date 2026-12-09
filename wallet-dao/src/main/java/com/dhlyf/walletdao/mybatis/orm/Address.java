package com.dhlyf.walletdao.mybatis.orm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

@Data
@TableName("address")
public class Address {

    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;
    /** 链上公开充值地址 */
    private String address;
    /** BIP-44 / SLIP-0010 派生路径引用（私钥永不离开冷钱包 Keystore V3） */
    private String hdPath;
    /** 公钥 SHA-256 短指纹 */
    private String keyFingerprint;
    private Date ctime;
    private Date mtime;
    private String chainType;

}
