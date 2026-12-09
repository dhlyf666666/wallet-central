<div align="center">

**🌐 English** &nbsp;|&nbsp; **[🇨🇳 简体中文](./README.zh-CN.md)**

<br/>

<img src="./docs/assets/hero-banner.svg" alt="Wallet Central Banner" width="100%" />

<br/>

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.2-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Mainnets](https://img.shields.io/badge/Mainnets-18%20Chains-0EA5E9?style=for-the-badge)](#18-supported-mainnets--cryptography-matrix)
[![Cold Enclave](https://img.shields.io/badge/Cold%20Vault-Air--Gap%20Ready-10B981?style=for-the-badge)](./docs/ARCHITECTURE.md)
[![Kafka](https://img.shields.io/badge/Kafka-Event%20Pipeline-231F20?style=for-the-badge&logo=apachekafka&logoColor=white)](https://kafka.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-F59E0B?style=for-the-badge)](./LICENSE)

<p align="center">
  <b>Exchange-grade open-source multi-chain hot/cold wallet custody, automated gas-sponsored sweeping, and deposit/withdrawal clearing infrastructure — 100% self-hosted, zero vendor lock-in.</b>
</p>

<p align="center">
  <a href="#why-wallet-central">Why Wallet Central</a> ·
  <a href="#operations-console-preview">Console Screenshots</a> ·
  <a href="#18-supported-mainnets--cryptography-matrix">18-Chain Matrix</a> ·
  <a href="#system-architecture--security-model">Architecture</a> ·
  <a href="#5-minute-zero-node-sandbox">5-Min Sandbox</a> ·
  <a href="#30-second-business-integration">Hook SPI</a> ·
  <a href="#sponsor--support">Sponsor</a> ·
  <a href="./README.zh-CN.md">中文文档</a>
</p>

</div>

---

## Why Wallet Central?

Teams building crypto exchanges, Web3 payment gateways, or institutional treasuries typically face a painful trade-off:
- **Commercial Custody SaaS (Fireblocks / Cobo, etc.):** \$2,000+/month minimum fees, volume-based revenue sharing, and black-box vendor lock-in.
- **DIY Single-Server Wallet Scripts:** Plaintext private keys sitting on internet-facing servers, missed deposits during RPC jitter, stranded ERC-20/TRC-20 token dust due to missing native gas, and months of rewrites for every non-EVM chain (Solana, Sui, Aptos, TON, XRPL).

**Wallet Central** gives you the **third option** — a battle-structured, **air-gap ready, 18-chain clearing engine** that you own end to end:

| Dimension | DIY Single-Node Scripts | Commercial Custody SaaS | **Wallet Central (Open Source)** |
| --- | :---: | :---: | :---: |
| **Key Security** | Plaintext keys on disk | 3rd-party MPC vendor | **In-memory `AES-256` vault + Dual `RSA-2048` offline signing, zero plaintext keys on disk** |
| **Chain Coverage** | 1–2 EVM chains | Paid per ecosystem | **18 Mainnets out of the box (EVM L1/L2 + Solana + Move + TON + TRON + UTXO + XRPL)** |
| **Concurrency & Reliability** | Polling drops blocks; race conditions | Vendor-managed | **3-stage Kafka pipeline + Redisson distributed locks + `FOR UPDATE` row-locked ledger** |
| **Token Dust Sweeping** | Manual gas funding | Automated (paid add-on) | **Automated threshold sweeping + dynamic hot-wallet gas top-up (`fee_transfer` ledger)** |
| **Local Dev Experience** | Requires heavy full nodes | Requires API keys | **Built-in local EVM JSON-RPC simulator & webhook verifier — full closed loop in 5 mins** |
| **Cost & Sovereignty** | High maintenance risk | \$2,000+ / mo | **100% Free & MIT Licensed, full private deployment** |

---

## Four Architectural Pillars

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🔐 Keystore V3 Enclave &amp; 3-Mode Multi-Sig / MPC Custody</h3>
      <ul>
        <li><b>Zero Keys in MySQL / Hot Hosts / Network</b>: MySQL <code>address</code> and all 18 hot workers store <b>only public addresses &amp; HD paths</b> — zero private keys ever touch DB or cross the network.</li>
        <li><b>Encrypted Keystore V3 + GF(2<sup>8</sup>) Shamir Split</b>: <code>PBKDF2-HMAC-SHA512</code> (210k iter) + <code>AES-256-GCM</code> vault with <code>M-of-N</code> Shamir quorum unlock.</li>
        <li><b>3 Configurable Multi-Sig Modes (Global or Per-Chain)</b>: Switch freely via <code>cold.multisig.mode</code> &amp; <code>cold.multisig.chain-modes.*</code> between <b><code>POLICY_QUORUM</code></b> (18-chain M-of-N Ed25519 co-signing), <b><code>ONCHAIN_MULTISIG</code></b> (Safe EIP-712 / TRON Permission / BIP-67 P2SH / Sui <code>0x03</code> / Aptos <code>0x01</code> / XRPL <code>SMT</code>), and <b><code>TSS_MPC</code></b> (<code>(t,n)</code> Threshold <code>secp256k1</code> ECDSA &amp; <code>Ed25519</code> FROST without key reconstruction).</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>⚡ 18 Mainnets, Process-Isolated Horizontal Scaling</h3>
      <ul>
        <li><b>Fault-Isolated Workers</b>: Every blockchain runs as its own Spring Boot worker — RPC congestion on one chain never stalls clearing on another.</li>
        <li><b>Zero-Boilerplate EVM Core</b>: Powered by <code>wallet-evm-core</code>, onboarding any new EIP-155 L1/L2 chain takes ~10 lines of configuration.</li>
        <li><b>Deep Non-EVM Nuances</b>: Built-in Solana skipped-slot tolerance, TRON bandwidth/energy estimation, and XRPL <code>delivered_amount</code> partial-payment attack protection.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🌊 Financial-Grade Event Clearing &amp; Auto-Sweeping</h3>
      <ul>
        <li><b>3-Stage Kafka Pipeline</b>: Decouples <code>block_number</code> → <code>tx</code> → <code>deposit</code> processing to absorb bursty block throughput smoothly.</li>
        <li><b>Auditable Sub-Account Ledger</b>: Every deposit and sweep updates row-locked <code>account</code> balances and writes immutable <code>account_transaction</code> records.</li>
        <li><b>Automated Gas Sponsorship</b>: Detects token deposit addresses lacking native gas, dispatches exact gas from the hot wallet, and sweeps funds to cold treasury automatically.</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔌 30-Second Upstream Integration (Hook SPI)</h3>
      <ul>
        <li><b>Clean Lifecycle Interfaces</b>: <code>DepositArrivalHook</code> (deposit notifications) and <code>WithdrawLifecycleHook</code> (incremental pull, txHash callback, cancellation).</li>
        <li><b>Language-Agnostic Signed Webhooks</b>: Built-in <code>HMAC-SHA256</code> + timestamp + nonce anti-replay HTTP webhooks with exponential backoff retries.</li>
        <li><b>Full Visual Control Plane</b>: Companion Spring Boot + Vue operations console with 9 financial auditing modules.</li>
      </ul>
    </td>
  </tr>
</table>

---

## Operations Console Preview

Wallet Central ships with a complete RBAC visual operations & auditing console (**[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** + **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)**):

<table>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>1. 18-Chain Custody Overview &amp; Quick Navigation</b></p>
      <img src="./docs/assets/console-overview.svg" alt="Operations Console Overview" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>2. Dynamic Multi-Chain Coins &amp; Token Contracts Governance</b></p>
      <img src="./docs/assets/console-coins.svg" alt="Multi-Chain Coins & Contracts" width="100%" />
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>3. On-Chain Deposit Clearing &amp; Withdrawal State Machine</b></p>
      <img src="./docs/assets/console-deposits-withdrawals.svg" alt="Deposit Clearing & Withdrawal State Machine" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>4. Automated Dust Sweeping, Gas Top-Up &amp; Webhook Audit</b></p>
      <img src="./docs/assets/console-sweeping-webhooks.svg" alt="Auto-Sweeping, Gas Top-Up & Webhook Audit" width="100%" />
    </td>
  </tr>
</table>

---

## Ecosystem Repositories

| Repository | Role | Tech Stack |
| --- | --- | --- |
| **[wallet-central](https://github.com/dhlyf666666/wallet-central)** *(Current)* | **18-Chain Hot Workers + Cold Signing Enclave + Hook SPI** | Java 21 · Spring Boot 3.3 · MyBatis-Plus · Kafka · Redisson · Web3j · Trident · BouncyCastle |
| **[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** | **Operations, Ledger Auditing & RBAC Control Plane Backend** | Java 17 (8+ compatible) · Spring Boot 2.5 · Spring Security · MyBatis · Druid · Redis |
| **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)** | **Visual Custody Operations Console Frontend** | Vue 2.6 · Element UI 2.15 · Vuex · Axios |

---

## 18 Supported Mainnets & Cryptography Matrix

| Ecosystem | Chain Code | Worker Module | Default Port | Offline Signing Algorithm | Address Derivation | Native & Token Standards |
| --- | :---: | --- | :---: | --- | --- | --- |
| **Ethereum** | `ETH` | `wallet-eth` | `8091` | ECDSA `secp256k1` (EIP-155 RLP) | EIP-55 `0x...` | `ETH` + ERC-20 |
| **BNB Chain** | `BNB` | `wallet-bsc` | `8092` | ECDSA `secp256k1` (`chainId=56`) | EIP-55 `0x...` | `BNB` + BEP-20 |
| **Polygon PoS** | `POLYGON` | `wallet-polygon` | `8101` | ECDSA `secp256k1` (`chainId=137`) | EIP-55 `0x...` | `POL` + Polygon ERC-20 |
| **Arbitrum One** | `ARB` | `wallet-arb` | `8102` | ECDSA `secp256k1` (`chainId=42161`) | EIP-55 `0x...` | `ETH` + Arbitrum ERC-20 |
| **Optimism** | `OP` | `wallet-op` | `8103` | ECDSA `secp256k1` (`chainId=10`) | EIP-55 `0x...` | `ETH` + OP ERC-20 |
| **Base L2** | `BASE` | `wallet-base` | `8104` | ECDSA `secp256k1` (`chainId=8453`) | EIP-55 `0x...` | `ETH` + Base ERC-20 |
| **Avalanche C** | `AVAX` | `wallet-avax` | `8105` | ECDSA `secp256k1` (`chainId=43114`) | EIP-55 `0x...` | `AVAX` + ARC-20 |
| **Solana** | `SOL` | `wallet-sol` | `8106` | `Ed25519` (`Compact-u16` Wire) | 32-byte Base58 | `SOL` + SPL Token |
| **Sui Network** | `SUI` | `wallet-sui` | `8107` | `Ed25519` (`Blake2b-256` Intent) | 32-byte `0x...` | `SUI` + Move Coin |
| **Aptos** | `APT` | `wallet-apt` | `8108` | `Ed25519` (BCS RawTransaction) | 32-byte `0x...` | `APT` + Move Coin |
| **TON** | `TON` | `wallet-ton` | `8109` | `Ed25519` (Wallet V4R2 BOC) | Base64Url `UQ...` | `TON` + TEP-74 Jettons |
| **TRON** | `TRX` | `wallet-tron` | `8093` | ECDSA `secp256k1` (Protobuf) | Base58Check `T...` | `TRX` + TRC-20 |
| **XRP Ledger** | `XRP` | `wallet-xrp` | `8110` | ECDSA `secp256k1` (`STX\0` SHA-512Half) | XRPL Base58 `r...` | `XRP` + Issued IOU |
| **Bitcoin** | `BTC` | `wallet-btc` | `8094` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `1...` | Native `BTC` UTXO |
| **Litecoin** | `LTC` | `wallet-ltc` | `8111` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `L...` (`0x30`) | Native `LTC` UTXO |
| **Dogecoin** | `DOGE` | `wallet-doge` | `8112` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `D...` (`0x1E`) | Native `DOGE` UTXO |
| **Filecoin** | `FIL` | `wallet-fil` | `8095` | ECDSA `secp256k1` (CBOR + Blake2b) | `f1...` (Base32) | Native `FIL` |
| **Aleo** | `ALEO` | `wallet-aleo` | `8096` | SnarkVM Execute Payload | `aleo1...` | Native `ALEO` |

---

## System Architecture & Security Model

```mermaid
flowchart TB
    subgraph Upstream["Upstream Business Layer (Exchange / Payment Gateway / Web3 App)"]
        BIZ["Order Engine & Core Accounting"]
    end

    subgraph HotCluster["Hot Wallet Zone — Subnet A (Block Scanning · Orchestration · Broadcast Only)"]
        HOOK["Hook SPI Gateway<br/>DepositArrivalHook · WithdrawLifecycleHook"]
        CORE["Clearing Core (wallet-service & wallet-evm-core)<br/>Row-Locked Crediting · Withdrawal FSM · Auto-Sweeping · Gas Top-Up · Exponential Retry"]
        WORKERS["18 Process-Isolated Chain Workers<br/>ETH · BNB · POLYGON · ARB · OP · BASE · AVAX<br/>SOL · SUI · APT · TON · TRX · XRP · BTC · LTC · DOGE · FIL · ALEO"]
    end

    subgraph Middleware["State & Event Backbone"]
        KAFKA[("Apache Kafka<br/>block_number → tx → deposit")]
        REDIS[("Redis & Redisson<br/>Address Cache / Distributed Locks")]
        MYSQL[("MySQL 8.0<br/>9 Core Financial & Audit Tables")]
    end

    subgraph ColdZone["Cold Signing Enclave — Subnet B (No Public Egress · Allowlisted Inbound Only)"]
        VAULT["Encrypted Keystore V3 (0600)<br/>PBKDF2-HMAC-SHA512 + AES-256-GCM"]
        SIGNER["BIP-32 / BIP-44 / SLIP-0010 HD Signer<br/>(secp256k1 + Ed25519 · Transient RAM Wipe)"]
    end

    subgraph AdminConsole["Visual Operations & Audit Console"]
        ADMIN["wallet-central-admin"]
        VUE["wallet-central-admin-vue"]
    end

    RPC(("18 Blockchain Nodes<br/>JSON-RPC / REST / gRPC"))

    BIZ <-->|"HMAC-SHA256 Signed Webhook / Spring SPI"| HOOK
    HOOK <--> CORE
    CORE <--> WORKERS
    WORKERS <--> KAFKA
    WORKERS <--> REDIS
    CORE <--> MYSQL
    WORKERS -->|"1. Dual RSA-2048 + Nonce (Unsigned Tx + Public fromAddress Only)"| SIGNER
    SIGNER <-->|"2. Derive Transient Child Key in RAM & Zeroize"| VAULT
    SIGNER -->|"3. Return Signed Raw Tx Hex / Base64 Only"| WORKERS
    SIGNER -->|"Store Public Address & HD Path Only (Zero Keys)"| MYSQL
    WORKERS <-->|"Scan Blocks & Broadcast Raw Tx"| RPC
    VUE <--> ADMIN
    ADMIN <--> MYSQL
    ADMIN <--> REDIS
```

---

## 5-Minute Zero-Node Sandbox

No 1 TB full node or external RPC API key required — `wallet-cold` includes a built-in **local EVM JSON-RPC simulator** and **upstream finance webhook verifier** so you can experience the entire closed-loop lifecycle on your laptop in 5 minutes:

### Step 1: Start Infrastructure (JDK 21 · MySQL 8 · Redis · Kafka)

Start a lightweight single-container KRaft Kafka broker if you don't already have one running:

```bash
docker run -d --name wallet-kafka -p 9092:9092 \
  -e KAFKA_NODE_ID=1 \
  -e KAFKA_PROCESS_ROLES=broker,controller \
  -e KAFKA_LISTENERS=PLAINTEXT://0.0.0.0:9092,CONTROLLER://0.0.0.0:9093 \
  -e KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://127.0.0.1:9092 \
  -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
  -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT \
  -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@127.0.0.1:9093 \
  -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
  apache/kafka:3.8.0
```

### Step 2: Initialize Schema & Run Full Build + 18-Chain Crypto Unit Tests

```bash
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql -h 127.0.0.1 -u root -p manage < manage_init.sql

mvn clean install
```

### Step 3: Launch Closed-Loop Services & Run Automated E2E Verification

```bash
./start-closed-loop.sh
./verify-closed-loop.sh
```

Expected end-to-end verification output:

```text
[1/6] Allocating encrypted deposit address from cold enclave ...   ✔ EIP-55 address created (AES-256 key stored)
[2/6] Simulating on-chain 1.50 ETH user deposit ...                ✔ Mined in local simulated block
[3/6] Verifying 3-stage Kafka clearing & sub-account ledger ...    ✔ deposit & account_transaction credited
[4/6] Verifying HMAC-SHA256 deposit arrival webhook delivery ...   ✔ Signature verified, notify status=1
[5/6] Staging upstream withdrawal order & incremental pull ...     ✔ Pulled by hot worker (SAVED -> PENDING)
[6/6] Verifying dual-RSA cold signing, broadcast & hash push ...   ✔ Broadcasted & callback pushed (status=3)
```

---

## 30-Second Business Integration

Connect deposits and withdrawals to any backend without proprietary RPC SDKs:

### Option A: Language-Agnostic Signed HTTP Webhooks (Zero Java Code)

```properties
wallet.hook.enabled=true
wallet.hook.app-id=my-exchange-prod
wallet.hook.secret=replace-with-your-256bit-hmac-secret
wallet.hook.base-url=https://internal-api.your-domain.com/wallet-hooks
```

Every callback includes `X-Wallet-AppId`, `X-Wallet-Timestamp`, `X-Wallet-Nonce`, and `X-Wallet-Signature` (`HMAC-SHA256`) headers with automatic persistent retry.

### Option B: In-Process Spring Bean SPI

```java
@Component
@Primary
public class CustomExchangeDepositHook implements DepositArrivalHook {
    @Override
    public HookDispatchResult onDepositArrived(DepositArrivalHookPayload payload) {
        ledgerGrpcClient.creditUser(payload.getTxHash(), payload.getToAddress(), payload.getAmount());
        return HookDispatchResult.ok("CREDITED");
    }
}
```

---

## Configurable 3-Mode Multi-Signature & Threshold Custody

Select your custody model globally (`cold.multisig.mode`) or mix modes per blockchain (`cold.multisig.chain-modes.<CHAIN>`) in `wallet-cold` — zero code changes required:

| Mode | Cryptographic Mechanism | Extra On-Chain Gas | Best For |
| --- | --- | :---: | --- |
| **`SINGLE`** *(default)* | 1-of-1 Keystore V3 (`PBKDF2-HMAC-SHA512` + `AES-256-GCM`) + `BIP-32/SLIP-0010` HD signing | Zero | Automated hot payouts |
| **`POLICY_QUORUM`** | GF($2^8$) Shamir `M-of-N` vault unlock + 18-chain `M-of-N` offline approver `Ed25519` co-signing gate | Zero | Unified 18-chain risk-officer approval |
| **`ONCHAIN_MULTISIG`** | EVM Safe EIP-712 `execTransaction`, TRON account permission multi-sig, BTC/LTC/DOGE BIP-67 P2SH `OP_CHECKMULTISIG`, Sui `0x03` MultiSig, Aptos `0x01` MultiEd25519, XRPL `SMT` | Chain-dependent | On-chain auditable treasury accounts |
| **`TSS_MPC`** | $(t, n)$ Threshold `secp256k1` ECDSA & Threshold `Ed25519` FROST over independent `AES-256-GCM` scalar shards (`mpc-shard-{i}.v3.json`, **never reconstructs private key**) | Zero | Institutional MPC custody across all 18 chains |

```properties
# Global default mode + M-of-N threshold
cold.multisig.mode=POLICY_QUORUM
cold.multisig.threshold=2
cold.multisig.total-signers=3

# Optional per-chain heterogeneous overrides on the same cold enclave
cold.multisig.chain-modes.ETH=TSS_MPC
cold.multisig.chain-modes.SOL=TSS_MPC
cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
```

---

## Roadmap

- [x] Air-gap ready dual RSA-2048 envelope + Keystore V3 (`PBKDF2-HMAC-SHA512` + `AES-256-GCM`) zero-key DB architecture
- [x] Pluggable `HMAC-SHA256` signed HTTP Webhooks & Java SPI hooks
- [x] Full 18-mainnet key derivation, offline signing, block scanning, withdrawal FSM & auto-sweeping
- [x] Full-stack RBAC visual operations & financial auditing console (9 core modules)
- [x] Pluggable 3-Mode Multi-Signature & Threshold Custody (`POLICY_QUORUM` + Shamir, `ONCHAIN_MULTISIG`, and `(t,n)` `TSS_MPC`)
- [ ] All-in-one `docker-compose` deployment stack (MySQL + Redis + Kafka + Cold/Hot + Console)
- [ ] Prometheus + Grafana observability dashboards (block lag, hot wallet balance alerts, sweep metrics)
- [ ] Gasless atomic sweeping via `CREATE2` / EIP-7702 pre-computed deposit accounts

---

## Documentation

- **[System Architecture & Data Flows](./docs/ARCHITECTURE.md)** ([中文说明](./README.zh-CN.md))
- **[Hook SPI & Signed Webhook Specification](./docs/HOOK_SPI.md)**
- **[Production Deployment & Security Hardening Guide](./docs/DEPLOYMENT.md)**
- **[Security Policy (SECURITY.md)](./SECURITY.md)** · **[Contributing Guide (CONTRIBUTING.md)](./CONTRIBUTING.md)**

---

## Sponsor & Support

If Wallet Central saves your team months of blockchain custody R&D or powers your production business, consider sponsoring ongoing multi-chain maintenance and open-source development:

- **Network:** `TRON (TRC-20 / TRX)` *(TRON network assets only, e.g., USDT-TRC20 / TRX)*
- **Address:**

```text
TAyjKbXhFkoiX3LfXjXXyiYJvs6tsq9uzu
```

<div align="center">
  <img src="./docs/assets/sponsor-tron.png" alt="TRON Sponsor QR Code" width="260" />
</div>

---

## License & Security Disclaimer

Released under the **[MIT License](./LICENSE)**. Digital asset custody carries high financial risk — before managing real funds in production, read **[SECURITY.md](./SECURITY.md)**, enforce strict network isolation around `wallet-cold`, rotate all cryptographic keys, and conduct an independent security audit.

---

<div align="center">
  <b>If Wallet Central helps your exchange, payment gateway, or Web3 product, please give it a ⭐ Star on GitHub!</b>
</div>
