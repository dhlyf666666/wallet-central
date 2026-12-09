package com.dhlyf.walletcold.multisig;

import cn.hutool.crypto.digest.DigestUtil;
import com.dhlyf.walletmodel.common.Chain;
import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模式一（POLICY_QUORUM）：全 18 链通用 M-of-N 离线审批员密码学协签策略引擎：
 * 1. 每名风控审批员拥有各自独立的 Ed25519 密钥对，冷钱包仅保存审批员公钥；
 * 2. 热钱包发起签名请求时，冷钱包根据 (chain, fromAddress, canonicalUnsignedPayload) 生成确定性 proposalId；
 * 3. 未凑齐 M 名不同审批员对 proposalId 的有效 Ed25519 数字签名时，冷钱包拦截签名并返回待审批提案；
 * 4. 凑齐 M-of-N 密码学签名后，冷钱包放行单次链上签名并将该提案标记为 EXECUTED（防重复放行）。
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class PolicyQuorumEngine {

    public static final String PENDING_PREFIX = "MULTISIG_PENDING_QUORUM:";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final MultisigProperties properties;

    /** approverId -> 32-byte Ed25519 public key hex */
    private final Map<String, String> approverPublicKeys = new ConcurrentHashMap<>();
    /** proposalId -> Proposal (includes pending, approved, executed, and rejected audit records) */
    private final Map<String, QuorumProposal> proposals = new ConcurrentHashMap<>();
    /** intentKey -> currently active (PENDING_QUORUM or APPROVED_READY) proposalId */
    private final Map<String, String> activeProposalByIntent = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong proposalSeq = new java.util.concurrent.atomic.AtomicLong(1L);

    @PostConstruct
    public void init() {
        if (properties.getApprovers() != null) {
            for (Map.Entry<String, String> entry : properties.getApprovers().entrySet()) {
                registerApprover(entry.getKey(), entry.getValue());
            }
        }
    }

    public void registerApprover(String approverId, String ed25519PubKeyHex) {
        if (!StringUtils.hasText(approverId) || !StringUtils.hasText(ed25519PubKeyHex)) {
            throw new IllegalArgumentException("approverId and ed25519PubKeyHex are required");
        }
        String cleanHex = cleanHex(ed25519PubKeyHex);
        byte[] pubBytes = Hex.decode(cleanHex);
        if (pubBytes.length != 32) {
            throw new IllegalArgumentException("Approver Ed25519 public key must be 32 bytes (64 hex chars)");
        }
        // Validate point syntax via BouncyCastle
        new Ed25519PublicKeyParameters(pubBytes, 0);
        approverPublicKeys.put(approverId.trim(), cleanHex);
        log.info("[POLICY_QUORUM] 注册多签风控审批员 approverId={}, pubKey={}", approverId.trim(), cleanHex);
    }

    public void removeApprover(String approverId) {
        approverPublicKeys.remove(approverId);
    }

    public Map<String, String> listApprovers() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(approverPublicKeys));
    }

    /**
     * 辅助生成新的审批员 Ed25519 密钥对（私钥仅一次性返回给对应审批员硬件/本地保存，冷钱包仅注册公钥）。
     */
    public Map<String, String> generateAndRegisterApproverKeypair(String approverId) {
        byte[] seed = new byte[32];
        SECURE_RANDOM.nextBytes(seed);
        Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed, 0);
        String pubHex = Hex.toHexString(priv.generatePublicKey().getEncoded());
        String privHex = Hex.toHexString(seed);
        java.util.Arrays.fill(seed, (byte) 0);

        registerApprover(approverId, pubHex);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("approverId", approverId);
        out.put("publicKeyHex", pubHex);
        out.put("privateKeyHexOnce", privHex);
        return out;
    }

    /**
     * 检查或创建待审批多签提案：
     * - 若已集齐 M-of-N 有效审批员签名，则原子消费该提案（标记为 EXECUTED 并移出活跃队列，防止旧签名重放）并放行单次链上签名；
     * - 若尚未集齐，则抛出 QuorumPendingException（由上层返回 code=202 待多签审批响应）。
     */
    public synchronized void enforceQuorumOrThrow(Chain chain, String fromAddress, String toAddress,
                                                  String amountSummary, String canonicalIntent) {
        int requiredM = properties.getThreshold();
        String intentKey = DigestUtil.sha256Hex(chain.name() + "|"
                + String.valueOf(fromAddress).trim().toLowerCase() + "|" + canonicalIntent);

        String activeId = activeProposalByIntent.get(intentKey);
        QuorumProposal proposal = activeId != null ? proposals.get(activeId) : null;

        if (proposal == null || "EXECUTED".equals(proposal.getStatus())) {
            long seq = proposalSeq.getAndIncrement();
            String newId = DigestUtil.sha256Hex(intentKey + "|seq=" + seq);
            proposal = new QuorumProposal();
            proposal.setProposalId(newId);
            proposal.setIntentKey(intentKey);
            proposal.setChainType(chain.name());
            proposal.setFromAddress(fromAddress);
            proposal.setToAddress(toAddress);
            proposal.setAmountSummary(amountSummary);
            proposal.setRequiredApprovals(requiredM);
            proposal.setStatus("PENDING_QUORUM");
            proposal.setCreatedAtEpochSec(Instant.now().getEpochSecond());
            proposals.put(newId, proposal);
            activeProposalByIntent.put(intentKey, newId);
            log.info("[POLICY_QUORUM] 创建待多签审批提案 proposalId={}, chain={}, from={}, to={}, amount={}, need={}",
                    newId, chain, fromAddress, toAddress, amountSummary, requiredM);
        }

        proposal.setRequiredApprovals(requiredM);
        if ("REJECTED".equals(proposal.getStatus())) {
            activeProposalByIntent.remove(intentKey, proposal.getProposalId());
            throw new SecurityException("Quorum proposal was rejected by risk officer: " + proposal.getProposalId());
        }
        if (proposal.getApproverSignatures().size() < requiredM) {
            throw new QuorumPendingException(
                    proposal.getProposalId(), proposal.getApproverSignatures().size(), requiredM);
        }
        proposal.setStatus("EXECUTED");
        proposal.setExecutedAtEpochSec(Instant.now().getEpochSecond());
        activeProposalByIntent.remove(intentKey, proposal.getProposalId());
        log.info("[POLICY_QUORUM] 提案已满足 {}/{} 多签仲裁并一次性核销放行 proposalId={}",
                proposal.getApproverSignatures().size(), requiredM, proposal.getProposalId());
    }

    /**
     * 审批员提交针对 proposalId 的离线 Ed25519 数字签名。
     */
    public QuorumProposal submitApproval(String proposalId, String approverId, String signatureHex) {
        QuorumProposal proposal = proposals.get(proposalId);
        if (proposal == null) {
            throw new IllegalArgumentException("Multisig proposal not found: " + proposalId);
        }
        String pubHex = approverPublicKeys.get(approverId);
        if (pubHex == null) {
            throw new SecurityException("Unregistered approverId: " + approverId);
        }
        byte[] sigBytes = Hex.decode(cleanHex(signatureHex));
        if (sigBytes.length != 64) {
            throw new SecurityException("Invalid Ed25519 approval signature length");
        }

        byte[] message = proposalSigningMessage(proposalId, proposal.getChainType(), proposal.getFromAddress());
        Ed25519PublicKeyParameters pubKey = new Ed25519PublicKeyParameters(Hex.decode(pubHex), 0);
        Ed25519Signer verifier = new Ed25519Signer();
        verifier.init(false, pubKey);
        verifier.update(message, 0, message.length);
        if (!verifier.verifySignature(sigBytes)) {
            throw new SecurityException("Ed25519 cryptographic approval signature verification failed for " + approverId);
        }

        synchronized (proposal) {
            if ("EXECUTED".equals(proposal.getStatus()) || "REJECTED".equals(proposal.getStatus())) {
                throw new IllegalStateException("Proposal is already in terminal state: " + proposal.getStatus());
            }
            proposal.getApproverSignatures().put(approverId, cleanHex(signatureHex));
            int count = proposal.getApproverSignatures().size();
            int requiredM = properties.getThreshold();
            proposal.setRequiredApprovals(requiredM);
            if (count >= requiredM) {
                proposal.setStatus("APPROVED_READY");
            }
            log.info("[POLICY_QUORUM] 审批员验签通过 proposalId={}, approverId={}, progress={}/{}",
                    proposalId, approverId, count, requiredM);
            return proposal;
        }
    }

    public QuorumProposal rejectProposal(String proposalId, String approverId, String reason) {
        if (!approverPublicKeys.containsKey(approverId)) {
            throw new SecurityException("Unregistered approverId: " + approverId);
        }
        QuorumProposal proposal = proposals.get(proposalId);
        if (proposal == null) {
            throw new IllegalArgumentException("Multisig proposal not found: " + proposalId);
        }
        synchronized (proposal) {
            if ("EXECUTED".equals(proposal.getStatus())) {
                throw new IllegalStateException("Proposal already executed");
            }
            proposal.setStatus("REJECTED");
            proposal.setRejectReason(approverId + ": " + (reason == null ? "REJECTED" : reason));
            if (proposal.getIntentKey() != null) {
                activeProposalByIntent.remove(proposal.getIntentKey(), proposalId);
            }
            return proposal;
        }
    }

    public List<QuorumProposal> listProposals(String statusFilter) {
        List<QuorumProposal> out = new ArrayList<>();
        for (QuorumProposal p : proposals.values()) {
            if (!StringUtils.hasText(statusFilter) || statusFilter.equalsIgnoreCase(p.getStatus())) {
                out.add(p);
            }
        }
        out.sort((a, b) -> Long.compare(b.getCreatedAtEpochSec(), a.getCreatedAtEpochSec()));
        return out;
    }

    public QuorumProposal getProposal(String proposalId) {
        return proposals.get(proposalId);
    }

    /**
     * 规范化待审批签名消息：WALLET_CENTRAL_QUORUM_V1:{chain}:{fromAddress}:{proposalId}
     */
    public static byte[] proposalSigningMessage(String proposalId, String chainType, String fromAddress) {
        String msg = "WALLET_CENTRAL_QUORUM_V1:" + chainType + ":"
                + String.valueOf(fromAddress).trim().toLowerCase() + ":" + proposalId;
        return msg.getBytes(StandardCharsets.UTF_8);
    }

    public static String signProposalForApprover(String approverPrivateKeyHex, String proposalId,
                                                 String chainType, String fromAddress) {
        byte[] seed = Hex.decode(cleanHex(approverPrivateKeyHex));
        try {
            Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seed, 0);
            byte[] msg = proposalSigningMessage(proposalId, chainType, fromAddress);
            Ed25519Signer signer = new Ed25519Signer();
            signer.init(true, priv);
            signer.update(msg, 0, msg.length);
            return Hex.toHexString(signer.generateSignature());
        } finally {
            java.util.Arrays.fill(seed, (byte) 0);
        }
    }

    private static String cleanHex(String hex) {
        String s = hex.trim();
        return (s.startsWith("0x") || s.startsWith("0X")) ? s.substring(2).toLowerCase() : s.toLowerCase();
    }

    @Data
    public static class QuorumProposal {
        private String proposalId;
        private String intentKey;
        private String chainType;
        private String fromAddress;
        private String toAddress;
        private String amountSummary;
        private int requiredApprovals;
        private String status;
        private String rejectReason;
        private long createdAtEpochSec;
        private long executedAtEpochSec;
        private Map<String, String> approverSignatures = new LinkedHashMap<>();
    }

    public static class QuorumPendingException extends RuntimeException {
        private final String proposalId;
        private final int currentApprovals;
        private final int requiredApprovals;

        public QuorumPendingException(String proposalId, int currentApprovals, int requiredApprovals) {
            super(PENDING_PREFIX + proposalId + " (" + currentApprovals + "/" + requiredApprovals + ")");
            this.proposalId = proposalId;
            this.currentApprovals = currentApprovals;
            this.requiredApprovals = requiredApprovals;
        }

        public String getProposalId() {
            return proposalId;
        }

        public int getCurrentApprovals() {
            return currentApprovals;
        }

        public int getRequiredApprovals() {
            return requiredApprovals;
        }
    }
}
