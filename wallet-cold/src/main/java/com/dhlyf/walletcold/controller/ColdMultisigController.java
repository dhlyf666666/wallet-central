package com.dhlyf.walletcold.controller;

import com.dhlyf.walletcold.multisig.MultisigProperties;
import com.dhlyf.walletcold.multisig.OnChainMultisigEngine;
import com.dhlyf.walletcold.multisig.PolicyQuorumEngine;
import com.dhlyf.walletcold.multisig.ShamirSecretSharing;
import com.dhlyf.walletcold.multisig.SigningCustodyMode;
import com.dhlyf.walletcold.multisig.TssMpcEngine;
import com.dhlyf.walletcold.security.ColdKeyVault;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.common.CommonResult;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 三模式可配置多签与门限托管管理控制器：
 * 1. 全局与按公链签名模式查询与动态切换 (SINGLE / POLICY_QUORUM / ONCHAIN_MULTISIG / TSS_MPC)；
 * 2. GF(2^8) Shamir 门限秘密分片拆分与 M-of-N 协同解锁 Keystore V3 金库；
 * 3. POLICY_QUORUM 审批员 Ed25519 公钥注册、待签提案列表、离线数字签名审批与驳回；
 * 4. ONCHAIN_MULTISIG 链上原生多签账户派生（Safe / TRON Permission / BTC-LTC-DOGE BIP-67 P2SH / Sui 0x03 / Aptos 0x01 / XRPL SignerList）；
 * 5. TSS_MPC (t, n) 门限分片状态监控、DKG 建账与分片在线容错管理。
 */
@RestController
@Slf4j
@RequiredArgsConstructor
public class ColdMultisigController {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ColdKeyVault coldKeyVault;
    private final MultisigProperties multisigProperties;
    private final PolicyQuorumEngine policyQuorumEngine;
    private final OnChainMultisigEngine onChainMultisigEngine;
    private final TssMpcEngine tssMpcEngine;

    @Value("${cold.admin-token:}")
    private String coldAdminToken;

    /** Shamir 门限协同解锁暂存槽：shareCoordX -> encodedShareString（凑齐 M 份解锁后立即清空擦除） */
    private final Map<Integer, String> pendingShamirShares = new ConcurrentHashMap<>();
    private volatile int pendingShamirRequiredM = 0;

    // ==================== 1. 多签模式全局与分链配置管理 ====================

    @GetMapping("/cold/multisig/config")
    public CommonResult<Map<String, Object>> getMultisigConfig() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("globalMode", multisigProperties.getMode());
        data.put("threshold", multisigProperties.getThreshold());
        data.put("totalSigners", multisigProperties.getTotalSigners());
        data.put("chainOverrides", multisigProperties.getChainModes());
        data.put("effectiveChainModes", multisigProperties.snapshotEffectiveChainModes());
        data.put("safeContracts", multisigProperties.getSafeContracts());
        data.put("approvers", policyQuorumEngine.listApprovers());
        data.put("pendingProposalCount", policyQuorumEngine.listProposals("PENDING_QUORUM").size());
        data.put("shamirCollectedShares", pendingShamirShares.size());
        data.put("shamirRequiredShares", pendingShamirRequiredM);
        data.put("mpcStatus", tssMpcEngine.statusSnapshot());
        return new CommonResult<>(0, "success", data);
    }

    @PutMapping("/cold/multisig/config")
    public CommonResult<Map<String, Object>> updateMultisigConfig(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody MultisigConfigUpdateReq req) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        SigningCustodyMode newMode = StringUtils.hasText(req.getMode())
                ? SigningCustodyMode.valueOf(req.getMode().trim().toUpperCase()) : null;
        Map<String, SigningCustodyMode> parsedChainModes = null;
        if (req.getChainModes() != null) {
            parsedChainModes = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : req.getChainModes().entrySet()) {
                parsedChainModes.put(e.getKey(), SigningCustodyMode.valueOf(e.getValue().trim().toUpperCase()));
            }
        }
        multisigProperties.validateAndUpdate(newMode, parsedChainModes, req.getThreshold(), req.getTotalSigners());
        if (req.getSafeContracts() != null) {
            multisigProperties.getSafeContracts().putAll(req.getSafeContracts());
        }
        log.info("[COLD_MULTISIG_CONFIG] 更新多签配置 globalMode={}, threshold={}-of-{}, chainOverrides={}",
                multisigProperties.getMode(), multisigProperties.getThreshold(),
                multisigProperties.getTotalSigners(), multisigProperties.getChainModes());
        return getMultisigConfig();
    }

    // ==================== 2. GF(2^8) Shamir 门限秘密分片拆分与协同金库解锁 ====================

    @PostMapping("/cold/vault/shamir/split")
    public CommonResult<Map<String, Object>> splitVaultSecretWithShamir(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody ShamirSplitReq req) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        int m = req.getThreshold() != null ? req.getThreshold() : multisigProperties.getThreshold();
        int n = req.getTotalShares() != null ? req.getTotalShares() : multisigProperties.getTotalSigners();

        byte[] secretBytes;
        char[] passChars = null;
        try {
            if (StringUtils.hasText(req.getPassphrase())) {
                secretBytes = req.getPassphrase().trim().getBytes(StandardCharsets.UTF_8);
                passChars = req.getPassphrase().trim().toCharArray();
            } else {
                byte[] rnd = new byte[32];
                SECURE_RANDOM.nextBytes(rnd);
                String generatedHex = Hex.toHexString(rnd);
                Arrays.fill(rnd, (byte) 0);
                secretBytes = generatedHex.getBytes(StandardCharsets.UTF_8);
                passChars = generatedHex.toCharArray();
            }

            Map<String, String> hotAddresses = null;
            if (Boolean.TRUE.equals(req.getInitializeVault())) {
                hotAddresses = coldKeyVault.initializeNewVault(passChars, req.getMnemonic());
                if (Boolean.TRUE.equals(req.getLockImmediately())) {
                    coldKeyVault.lock();
                }
            }

            List<String> shares = ShamirSecretSharing.split(secretBytes, m, n);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("scheme", "GF(2^8) Shamir Secret Sharing (0x11B)");
            out.put("threshold", m);
            out.put("totalShares", n);
            out.put("shares", shares);
            if (hotAddresses != null) {
                out.put("hotAddresses", hotAddresses);
            }
            return new CommonResult<>(0, "success", out);
        } finally {
            if (passChars != null) {
                Arrays.fill(passChars, '\0');
            }
        }
    }

    @PostMapping("/cold/vault/shamir/unlock-share")
    public synchronized CommonResult<Map<String, Object>> submitShamirUnlockShare(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, String> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        String shareStr = body.get("share");
        String custodianId = body.getOrDefault("custodianId", "custodian");
        ShamirSecretSharing.ParsedShare parsed = ShamirSecretSharing.parseAndVerifyShare(shareStr);
        Arrays.fill(parsed.payload(), (byte) 0);

        if (pendingShamirRequiredM > 0 && pendingShamirRequiredM != parsed.m()) {
            pendingShamirShares.clear();
        }
        pendingShamirRequiredM = parsed.m();
        pendingShamirShares.put(parsed.x(), shareStr.trim());
        log.info("[SHAMIR_VAULT] 收到保管人 {} 提交的分片 #{}，当前进度 {}/{}",
                custodianId, parsed.x(), pendingShamirShares.size(), parsed.m());

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("requiredShares", parsed.m());
        resp.put("collectedShares", pendingShamirShares.size());

        if (pendingShamirShares.size() >= parsed.m()) {
            byte[] reconstructed = null;
            try {
                reconstructed = ShamirSecretSharing.combine(new ArrayList<>(pendingShamirShares.values()));
                String passphrase = new String(reconstructed, StandardCharsets.UTF_8);
                Map<String, String> hotAddresses = coldKeyVault.unlockOrInitialize(passphrase);
                resp.put("unlocked", true);
                resp.put("hotAddresses", hotAddresses);
                log.info("[SHAMIR_VAULT] 已集齐 {}/{} 分片，成功重构主口令并解锁 Keystore V3 金库，内存分片已销毁",
                        parsed.m(), parsed.n());
            } finally {
                if (reconstructed != null) {
                    Arrays.fill(reconstructed, (byte) 0);
                }
                pendingShamirShares.clear();
                pendingShamirRequiredM = 0;
            }
        } else {
            resp.put("unlocked", false);
        }
        return new CommonResult<>(0, "success", resp);
    }

    @DeleteMapping("/cold/vault/shamir/pending")
    public CommonResult<Boolean> clearPendingShamirShares(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        pendingShamirShares.clear();
        pendingShamirRequiredM = 0;
        return new CommonResult<>(0, "success", true);
    }

    // ==================== 3. POLICY_QUORUM 审批员与多签提案工作流 ====================

    @GetMapping("/cold/multisig/approvers")
    public CommonResult<Map<String, String>> listApprovers() {
        return new CommonResult<>(0, "success", policyQuorumEngine.listApprovers());
    }

    @PostMapping("/cold/multisig/approvers")
    public CommonResult<Map<String, String>> registerOrGenerateApprover(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, String> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        String approverId = body.get("approverId");
        String pubKeyHex = body.get("ed25519PubKeyHex");
        if (StringUtils.hasText(pubKeyHex)) {
            policyQuorumEngine.registerApprover(approverId, pubKeyHex);
            return new CommonResult<>(0, "success", Map.of("approverId", approverId.trim(), "publicKeyHex", pubKeyHex.trim()));
        }
        return new CommonResult<>(0, "success", policyQuorumEngine.generateAndRegisterApproverKeypair(approverId));
    }

    @DeleteMapping("/cold/multisig/approvers/{approverId}")
    public CommonResult<Boolean> removeApprover(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @PathVariable("approverId") String approverId) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        policyQuorumEngine.removeApprover(approverId);
        return new CommonResult<>(0, "success", true);
    }

    @GetMapping("/cold/multisig/proposals")
    public CommonResult<List<PolicyQuorumEngine.QuorumProposal>> listProposals(
            @RequestParam(value = "status", required = false) String status) {
        return new CommonResult<>(0, "success", policyQuorumEngine.listProposals(status));
    }

    @PostMapping("/cold/multisig/proposals/{proposalId}/approve")
    public CommonResult<PolicyQuorumEngine.QuorumProposal> approveProposal(
            @PathVariable("proposalId") String proposalId,
            @RequestBody Map<String, String> body) {
        String approverId = body.get("approverId");
        String signatureHex = body.get("signatureHex");
        return new CommonResult<>(0, "success", policyQuorumEngine.submitApproval(proposalId, approverId, signatureHex));
    }

    @PostMapping("/cold/multisig/proposals/{proposalId}/reject")
    public CommonResult<PolicyQuorumEngine.QuorumProposal> rejectProposal(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @PathVariable("proposalId") String proposalId,
            @RequestBody Map<String, String> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        String approverId = body.get("approverId");
        String reason = body.get("reason");
        return new CommonResult<>(0, "success", policyQuorumEngine.rejectProposal(proposalId, approverId, reason));
    }

    // ==================== 4. ONCHAIN_MULTISIG 链上原生多签账户描述符 ====================

    @GetMapping("/cold/multisig/onchain/account")
    public CommonResult<OnChainMultisigEngine.MultisigAccountDescriptor> describeOnChainMultisig(
            @RequestParam("chainType") String chainType) {
        Chain chain = Chain.valueOf(chainType.trim().toUpperCase());
        return new CommonResult<>(0, "success", onChainMultisigEngine.describeOnChainMultisigAccount(chain));
    }

    // ==================== 5. TSS_MPC (t, n) 门限签名分片管理 ====================

    @GetMapping("/cold/multisig/mpc/status")
    public CommonResult<Map<String, Object>> mpcStatus() {
        return new CommonResult<>(0, "success", tssMpcEngine.statusSnapshot());
    }

    @PostMapping("/cold/multisig/mpc/keygen")
    public CommonResult<TssMpcEngine.MpcKeyMeta> generateMpcKey(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, String> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        Chain chain = Chain.valueOf(String.valueOf(body.get("chainType")).trim().toUpperCase());
        String existingAddress = body.get("address");
        if (StringUtils.hasText(existingAddress)) {
            return new CommonResult<>(0, "success", tssMpcEngine.ensureMpcShardsForAddress(chain, existingAddress.trim()));
        }
        return new CommonResult<>(0, "success", tssMpcEngine.generateNewMpcAccount(chain));
    }

    @PostMapping("/cold/multisig/mpc/shard-state")
    public CommonResult<Map<String, Object>> setMpcShardOnlineState(
            @RequestHeader(value = "X-Cold-Admin-Token", required = false) String providedToken,
            @RequestBody Map<String, Object> body) {
        if (!isAdminAuthorized(providedToken)) {
            return CommonResult.failed(403, "FORBIDDEN_INVALID_ADMIN_TOKEN");
        }
        int shardIndex = Integer.parseInt(String.valueOf(body.get("shardIndex")));
        boolean online = Boolean.parseBoolean(String.valueOf(body.get("online")));
        tssMpcEngine.setShardOnline(shardIndex, online);
        return new CommonResult<>(0, "success", tssMpcEngine.statusSnapshot());
    }

    private boolean isAdminAuthorized(String providedToken) {
        if (!StringUtils.hasText(coldAdminToken) || !StringUtils.hasText(providedToken)) {
            return false;
        }
        return MessageDigest.isEqual(
                coldAdminToken.trim().getBytes(StandardCharsets.UTF_8),
                providedToken.trim().getBytes(StandardCharsets.UTF_8));
    }

    @Data
    public static class MultisigConfigUpdateReq {
        private String mode;
        private Integer threshold;
        private Integer totalSigners;
        private Map<String, String> chainModes;
        private Map<String, String> safeContracts;
    }

    @Data
    public static class ShamirSplitReq {
        private String passphrase;
        private String mnemonic;
        private Integer threshold;
        private Integer totalShares;
        private Boolean initializeVault;
        private Boolean lockImmediately;
    }
}
