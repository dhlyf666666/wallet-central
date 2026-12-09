package com.dhlyf.walletcold.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletcold.security.HdWalletDeriver;
import com.dhlyf.walletdao.mybatis.mapper.AddressMapper;
import com.dhlyf.walletdao.mybatis.orm.Address;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 冷钱包分层确定性（BIP-32 / BIP-44 / SLIP-0010）多公链充值地址派生接口：
 * 业务数据库 manage.address 仅持久化公开地址、HD 派生路径标识与公钥指纹，实现数据库与热钱包节点 100% 零私钥（无明文、亦无私钥密文）。
 */
@RestController
@RequestMapping("/cold/address")
@Slf4j
@RequiredArgsConstructor
public class ColdAddressController {

    private final ColdKeyVault coldKeyVault;
    private final AddressMapper addressMapper;

    @PostMapping("/generate")
    public CommonResult<List<AddressPublicVO>> generateBatch(@RequestBody GenerateReq req) {
        Chain chain = Chain.valueOf(req.getChainType().trim().toUpperCase());
        int count = (req.getCount() == null || req.getCount() <= 0) ? 1 : Math.min(req.getCount(), 100);
        List<AddressPublicVO> created = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            HdWalletDeriver.DerivedAddressMeta derived = coldKeyVault.deriveNextDepositAddress(chain);

            Address entity = new Address();
            entity.setAddress(derived.address());
            entity.setHdPath(derived.hdPath());
            entity.setKeyFingerprint(derived.keyFingerprint());
            entity.setChainType(chain.name());
            addressMapper.insert(entity);

            AddressPublicVO vo = new AddressPublicVO();
            vo.setId(entity.getId());
            vo.setChainType(chain.name());
            vo.setAddress(entity.getAddress());
            vo.setHdPath(entity.getHdPath());
            vo.setKeyFingerprint(entity.getKeyFingerprint());
            created.add(vo);
        }
        log.info("[COLD_HD_ADDRESS] 成功按 BIP-44/SLIP-0010 派生 {} 个 {} 充值地址（零私钥入库）", created.size(), chain);
        return CommonResult.success(created);
    }

    @PostMapping("/allocate")
    public CommonResult<AddressPublicVO> allocateOne(@RequestBody GenerateReq req) {
        req.setCount(1);
        CommonResult<List<AddressPublicVO>> res = generateBatch(req);
        return CommonResult.success(res.getData().get(0));
    }

    @GetMapping("/hot-wallets")
    public CommonResult<Map<String, String>> listHotWalletAddresses() {
        return CommonResult.success(coldKeyVault.getHotAddressesSnapshot());
    }

    @GetMapping("/list")
    public CommonResult<List<AddressPublicVO>> listAddresses(@RequestParam(required = false) String chainType) {
        LambdaQueryWrapper<Address> qw = new LambdaQueryWrapper<>();
        if (chainType != null && !chainType.isBlank()) {
            qw.eq(Address::getChainType, chainType.trim().toUpperCase());
        }
        qw.orderByDesc(Address::getId).last("LIMIT 50");
        List<Address> rows = addressMapper.selectList(qw);
        List<AddressPublicVO> out = new ArrayList<>(rows.size());
        for (Address a : rows) {
            AddressPublicVO vo = new AddressPublicVO();
            vo.setId(a.getId());
            vo.setChainType(a.getChainType());
            vo.setAddress(a.getAddress());
            vo.setHdPath(a.getHdPath());
            vo.setKeyFingerprint(a.getKeyFingerprint());
            out.add(vo);
        }
        return CommonResult.success(out);
    }

    @Data
    public static class GenerateReq {
        private String chainType = "ETH";
        private Integer count = 1;
    }

    @Data
    public static class AddressPublicVO {
        private Long id;
        private String chainType;
        private String address;
        private String hdPath;
        private String keyFingerprint;
    }
}
