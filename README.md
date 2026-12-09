<div align="center">

**🌐 English** &nbsp;|&nbsp; **[🇨🇳 简体中文](./README.zh-CN.md)**

<br/>

<img src="./docs/assets/hero-banner.svg" alt="Wallet Central Banner" width="100%" />

<br/>

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.2-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Mainnets](https://img.shields.io/badge/Mainnets-18%20Chains-0EA5E9?style=for-the-badge)](#18-supported-mainnets--cryptography-matrix)
[![Multi-Sig & MPC](https://img.shields.io/badge/Custody-Keystore%20V3%20%2B%203--Mode%20MultiSig-10B981?style=for-the-badge)](#configurable-3-mode-multi-signature--threshold-custody)
[![Kafka](https://img.shields.io/badge/Kafka-Event%20Pipeline-231F20?style=for-the-badge&logo=apachekafka&logoColor=white)](https://kafka.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-F59E0B?style=for-the-badge)](./LICENSE)

<p align="center">
  <b>Enterprise open-source multi-chain hot/cold wallet custody and clearing infrastructure across 18 blockchains — featuring zero-key database isolation, automated gas-sponsored sweeping, and 3 configurable multi-sig / MPC custody modes.</b>
</p>

<p align="center">
  <a href="./docs/API.md"><b>📘 API Reference</b></a> ·
  <a href="./docs/DEPLOYMENT.md"><b>🚀 Deployment Guide</b></a> ·
  <a href="#end-to-end-clearing-lifecycle">Clearing Lifecycle</a> ·
  <a href="#configurable-3-mode-multi-signature--threshold-custody">3-Mode Multi-Sig &amp; MPC</a> ·
  <a href="#operations-console-preview">Console Preview</a> ·
  <a href="#5-minute-local-sandbox">5-Min Sandbox</a> ·
  <a href="#sponsor--support">Sponsor</a> ·
  <a href="./README.zh-CN.md"><b>🇨🇳 中文文档</b></a>
</p>

</div>

---

## Why Wallet Central?

Engineering teams building digital asset exchanges, payment gateways, or institutional custody platforms typically face a difficult architectural trade-off:
- **Commercial Custody SaaS (Fireblocks / Cobo, etc.):** High monthly platform minimums, volume-based fee tiers, and vendor lock-in over core accounting and risk policies.
- **Ad-Hoc Single-Node Wallet Scripts:** Plaintext private keys stored on internet-facing hosts or databases, missed deposits under RPC instability, stranded ERC-20/TRC-20 token balances due to insufficient native gas on user deposit accounts, and costly ground-up rewrites for every non-EVM blockchain.

**Wallet Central provides a complete, self-hosted open-source alternative — combining strict cold/hot wallet separation, 18-mainnet clearing, configurable 3-mode multi-signature / MPC custody, and a full RBAC auditing console:**

| Architectural Dimension | Single-Node Wallet Scripts | Commercial Custody SaaS | **Wallet Central (Open Source)** |
| --- | :---: | :---: | :---: |
| **Key Custody Security** | Private keys persisted in DB or config files | Third-party managed | **100% zero private keys in MySQL & hot wallets; cold wallet seals seed via Keystore V3 (`PBKDF2` + `AES-256-GCM`)** |
| **Multi-Sig & Threshold Signing** | Unsupported or single-chain only | Enterprise add-on | **3 built-in modes (Off-Chain Policy Quorum, On-Chain Native Multi-Sig, and `(t,n)` TSS/MPC), selectable via config** |
| **Mainnet Coverage** | 1–2 EVM networks | Metered per ecosystem | **18 Mainnets built in (EVM L1/L2 + Solana + Move + TON + TRON + UTXO + XRPL) with selective per-chain deployment** |
| **Token Fund Consolidation** | Manual gas funding | Automated (paid) | **Automated threshold sweeping + precision hot-wallet native gas sponsorship (`fee_transfer` audit ledger)** |
| **Upstream Integration** | Tightly coupled | Proprietary SDKs | **Language-agnostic `HMAC-SHA256` signed HTTP Webhooks & Java SPI across Go, Node.js, Python, PHP, and Java** |
| **Local Verification** | Requires heavy full nodes | Requires external API keys | **Built-in simulated EVM JSON-RPC node & webhook sandbox — full closed-loop E2E verification in 5 minutes** |

---

## End-to-End Clearing Lifecycle

Wallet Central standardizes heterogeneous multi-chain custody into **4 deterministic operational stages**:

1. **Deterministic Deposit Address Allocation:** Upstream services invoke `POST /cold/address/allocate` on `wallet-cold` to derive user deposit addresses via `BIP-32 / BIP-44 / SLIP-0010`. Only the public address, HD derivation path, and public key fingerprint are stored in MySQL — **never a private key**.
2. **Event-Driven Block Scanning & Atomic Crediting:** Per-chain hot wallets stream blocks through a 3-stage Kafka pipeline (`block_number → tx → deposit`). Once confirmation finality is reached, the engine atomically persists the deposit, updates the row-locked sub-account balance, records an immutable ledger entry, and dispatches a signed `POST /hook/deposit/arrive` webhook.
3. **Automated Gas Sponsorship & Fund Consolidation:** Scheduled consolidation jobs scan sub-accounts exceeding `min_collect_amount`. If a token deposit address lacks native gas (`ETH` / `TRX`), the hot wallet automatically dispatches exact gas sponsorship first, then sweeps settled balances into your designated cold wallet collection address.
4. **Offline Cold Signing & Withdrawal Broadcast:** Hot wallets incrementally pull approved payout orders (`POST /hook/withdraw/pull`), acquire an optimistic CAS state lock to prevent double-spending, and transmit **only the unsigned payload and public `fromAddress`** inside a dual `RSA-2048` envelope to `wallet-cold`. After single-sig or multi-sig/MPC signing, the hot wallet broadcasts the raw transaction and reports the `txHash` (`POST /hook/withdraw/push`).

---

## Core Architectural Pillars

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🔐 Zero-Key Database &amp; Cold Wallet Keystore V3</h3>
      <ul>
        <li><b>Eliminates Public-Host Key Exposure</b>: Neither MySQL nor any of the 18 internet-facing hot wallets store or transmit private keys (plaintext or encrypted).</li>
        <li><b>Unified 18-Chain HD Seed &amp; Shamir Split</b>: <code>wallet-cold</code> seals a 512-bit master seed with <code>PBKDF2-HMAC-SHA512</code> (210,000 iterations) + <code>AES-256-GCM</code>, wipes derived child keys in RAM immediately after signing, and supports <code>M-of-N</code> <b>Shamir Secret Sharing</b> quorum unlock.</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>⚡ Process-Isolated Hot Wallets &amp; Dynamic Governance</h3>
      <ul>
        <li><b>Selective Per-Chain Deployment</b>: Each blockchain runs as an isolated Spring Boot hot wallet process — deploy only the chains your business operates, with zero cross-chain blast radius.</li>
        <li><b>Zero-Downtime Token Onboarding</b>: Register ERC-20, BEP-20, TRC-20, SPL, Move, and Jetton contracts, decimals, confirmations, and sweep thresholds live from the admin console.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🌊 Financial-Grade Ledger Integrity</h3>
      <ul>
        <li><b>Row-Locked Double-Entry Accounting</b>: Every deposit credit and sweep debit executes under <code>SELECT ... FOR UPDATE</code> pessimistic locking with full <code>account_transaction</code> audit trails.</li>
        <li><b>Optimistic CAS Payout State Machine</b>: Independent <code>REQUIRES_NEW</code> CAS transitions guarantee idempotent, double-spend-proof withdrawal execution.</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔌 Standardized Webhooks &amp; Resilient Delivery</h3>
      <ul>
        <li><b>4 Endpoints for Full Integration</b>: Signed <code>HMAC-SHA256</code> JSON envelopes with timestamp window and nonce anti-replay integrate cleanly with any backend stack.</li>
        <li><b>Persistent Backoff &amp; Manual Replay</b>: Failed upstream callbacks automatically retry with exponential backoff and support one-click replay from the operations console.</li>
      </ul>
    </td>
  </tr>
</table>

---

## Configurable 3-Mode Multi-Signature & Threshold Custody

Configure your signing policy globally (`cold.multisig.mode`) or override per blockchain (`cold.multisig.chain-modes.<CHAIN>`) within the same `wallet-cold` instance:

| Custody Mode | Cryptographic & Governance Mechanism | Extra On-Chain Gas | Target Scenario |
| --- | --- | :---: | --- |
| **`SINGLE`** *(default)* | 1-of-1 automated HD offline signing backed by Cold Wallet Keystore V3 | Zero | High-throughput automated hot-wallet payouts |
| **`POLICY_QUORUM`** | **Off-Chain Policy Quorum Multi-Sig:** Shamir `M-of-N` quorum unlock + 18-chain `M-of-N` risk-officer detached `Ed25519` approval signatures with one-time consumption anti-replay | **Zero** | Unified multi-officer risk approval across all 18 heterogeneous chains |
| **`ONCHAIN_MULTISIG`** | **On-Chain Native / Smart-Contract Multi-Sig:** EVM Safe EIP-712 `execTransaction`, TRON account permission multi-sig, BTC/LTC/DOGE BIP-67 `P2SH`, Sui `0x03` MultiSig, Aptos `0x01` `MultiEd25519`, XRPL `SMT` | Protocol-dependent | Publicly auditable on-chain institutional treasuries |
| **`TSS_MPC`** | **`(t, n)` Threshold Cryptography (MPC):** 2-round Threshold `secp256k1` ECDSA & Threshold `Ed25519` FROST partial-signature aggregation over isolated `AES-256-GCM` shards (**full private key never reconstructed in RAM**) | **Zero** | Institutional custody eliminating single-point private key reconstruction |

**Configuration Example (`wallet-cold` `application.properties` or CLI flags):**
```properties
# Global default: 2-of-3 Policy Quorum approval
cold.multisig.mode=POLICY_QUORUM
cold.multisig.threshold=2
cold.multisig.total-signers=3

# Optional: heterogeneous per-chain overrides active simultaneously
cold.multisig.chain-modes.ETH=TSS_MPC
cold.multisig.chain-modes.SOL=TSS_MPC
cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
```

---

## Operations Console Preview

Ships with a fine-grained RBAC visual operations and financial auditing control plane (**[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** + **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)**):

<table>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>1. 18-Chain Custody Overview &amp; Module Navigation</b></p>
      <img src="./docs/assets/console-overview.svg" alt="Operations Console Overview" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>2. Dynamic Multi-Chain Coins &amp; Smart Contract Governance</b></p>
      <img src="./docs/assets/console-coins.svg" alt="Multi-Chain Coins & Contracts" width="100%" />
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>3. Deposit Clearing &amp; Withdrawal State Machine Monitor</b></p>
      <img src="./docs/assets/console-deposits-withdrawals.svg" alt="Deposit Clearing & Withdrawal State Machine" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>4. Automated Consolidation, Gas Sponsorship &amp; Webhook Audit</b></p>
      <img src="./docs/assets/console-sweeping-webhooks.svg" alt="Auto-Sweeping, Gas Top-Up & Webhook Audit" width="100%" />
    </td>
  </tr>
</table>

---

## Ecosystem Repositories

| Repository | Architectural Role | Tech Stack |
| --- | --- | --- |
| **[wallet-central](https://github.com/dhlyf666666/wallet-central)** *(Current)* | **Core Custody & Clearing Engine**: Internal cold wallet (`wallet-cold`) + 18 blockchain hot wallets + Hook SPI gateway | Java 21 · Spring Boot 3.3 · MyBatis-Plus · Kafka · Redisson · Web3j · Trident · BouncyCastle |
| **[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** | **Operations & Auditing Backend**: 9 financial auditing APIs, dynamic token governance, multi-sig policy control & RBAC | Java 17 (8+ compatible) · Spring Boot 2.5 · Spring Security · MyBatis · Druid · Redis |
| **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)** | **Visual Operations Console Frontend**: Multi-chain reconciliation, clearing status monitor & financial Excel reporting | Vue 2.6 · Element UI 2.15 · Vuex · Axios |

---

## 18 Supported Mainnets & Cryptography Matrix

| Ecosystem | Chain Code | Hot Wallet Module | Default Port | Offline Signing Algorithm | Address Format | Asset Standards |
| --- | :---: | --- | :---: | --- | --- | --- |
| **Ethereum** | `ETH` | `wallet-eth` | `8091` | ECDSA `secp256k1` (EIP-155 RLP) | EIP-55 `0x...` | `ETH` + ERC-20 |
| **BNB Chain** | `BNB` | `wallet-bsc` | `8092` | ECDSA `secp256k1` (`chainId=56`) | EIP-55 `0x...` | `BNB` + BEP-20 |
| **TRON** | `TRX` | `wallet-tron` | `8093` | ECDSA `secp256k1` (Protobuf) | Base58Check `T...` | `TRX` + TRC-20 |
| **Bitcoin** | `BTC` | `wallet-btc` | `8094` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `1...` / P2SH `3...` | Native `BTC` UTXO |
| **Solana** | `SOL` | `wallet-sol` | `8106` | `Ed25519` (`Compact-u16` Wire) | 32-byte Base58 | `SOL` + SPL Token |
| **Sui Network** | `SUI` | `wallet-sui` | `8107` | `Ed25519` (`Blake2b-256` Intent) | 32-byte `0x...` | `SUI` + Move Coin |
| **Aptos** | `APT` | `wallet-apt` | `8108` | `Ed25519` (BCS RawTransaction) | 32-byte `0x...` | `APT` + Move Coin |
| **TON** | `TON` | `wallet-ton` | `8109` | `Ed25519` (Wallet V4R2 BOC) | Base64Url `UQ...` | `TON` + TEP-74 Jettons |
| **XRP Ledger** | `XRP` | `wallet-xrp` | `8110` | ECDSA `secp256k1` (`STX\0` SHA-512Half) | XRPL Base58 `r...` | `XRP` + Issued IOU |
| **Polygon PoS** | `POLYGON` | `wallet-polygon` | `8101` | ECDSA `secp256k1` (`chainId=137`) | EIP-55 `0x...` | `POL` + Polygon ERC-20 |
| **Arbitrum One** | `ARB` | `wallet-arb` | `8102` | ECDSA `secp256k1` (`chainId=42161`) | EIP-55 `0x...` | `ETH` + Arbitrum ERC-20 |
| **Optimism** | `OP` | `wallet-op` | `8103` | ECDSA `secp256k1` (`chainId=10`) | EIP-55 `0x...` | `ETH` + OP ERC-20 |
| **Base L2** | `BASE` | `wallet-base` | `8104` | ECDSA `secp256k1` (`chainId=8453`) | EIP-55 `0x...` | `ETH` + Base ERC-20 |
| **Avalanche C-Chain** | `AVAX` | `wallet-avax` | `8105` | ECDSA `secp256k1` (`chainId=43114`) | EIP-55 `0x...` | `AVAX` + ARC-20 |
| **Litecoin** | `LTC` | `wallet-ltc` | `8111` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `L...` / P2SH `M...` | Native `LTC` UTXO |
| **Dogecoin** | `DOGE` | `wallet-doge` | `8112` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `D...` | Native `DOGE` UTXO |
| **Filecoin** | `FIL` | `wallet-fil` | `8095` | ECDSA `secp256k1` (CBOR + Blake2b) | `f1...` (Base32) | Native `FIL` |
| **Aleo** | `ALEO` | `wallet-aleo` | `8096` | SnarkVM Execute Payload | `aleo1...` | Native `ALEO` |

---

## System Topology & Security Boundaries

```mermaid
flowchart TB
    subgraph Upstream["Upstream Business Layer (Exchange / Payment Gateway / Web3 Platform)"]
        BIZ["Order Engine & Core Accounting"]
    end

    subgraph HotCluster["Hot Wallet Zone — Subnet A (Zero Private Keys · Block Scanning, Clearing & Broadcast)"]
        HOOK["Hook SPI Gateway (Signed Webhooks / Java SPI)"]
        CORE["Clearing Core (Row-Locked Crediting · Payout FSM · Gas Sponsorship & Consolidation)"]
        WORKERS["18 Independent Hot Wallet Instances (Deployed Selectively)"]
    end

    subgraph Middleware["State & Messaging Backbone"]
        KAFKA[("Apache Kafka<br/>block_number → tx → deposit")]
        REDIS[("Redis & Redisson<br/>Address Cache / Distributed Locks")]
        MYSQL[("MySQL 8.0<br/>9 Core Financial Tables (Zero Keys)")]
    end

    subgraph ColdZone["Cold Wallet Zone — Subnet B (No Public Egress · Internal Allowlist Only)"]
        VAULT["Cold Wallet Keystore V3 + Shamir Quorum Unlock"]
        SIGNER["18-Chain Offline Signer & Multi-Sig Engine (SINGLE / POLICY_QUORUM / ONCHAIN_MULTISIG / TSS_MPC)"]
    end

    subgraph AdminConsole["Operations & Auditing Control Plane"]
        ADMIN["wallet-central-admin"]
        VUE["wallet-central-admin-vue"]
    end

    RPC(("Blockchain RPC Nodes"))

    BIZ <-->|"HMAC-SHA256 Signed Webhooks / Spring SPI"| HOOK
    HOOK <--> CORE
    CORE <--> WORKERS
    WORKERS <--> KAFKA
    WORKERS <--> REDIS
    CORE <--> MYSQL
    WORKERS -->|"1. Dual RSA-2048 Envelope (Unsigned Tx + Public fromAddress)"| SIGNER
    SIGNER <-->|"2. Multi-Sig Policy Check & Transient RAM Signing"| VAULT
    SIGNER -->|"3. Return Signed Raw Tx Bytes Only"| WORKERS
    SIGNER -->|"Persist Public Address & HD Path"| MYSQL
    WORKERS <-->|"Scan Blocks & Broadcast Raw Tx"| RPC
    VUE <--> ADMIN
    ADMIN <--> MYSQL
    ADMIN <--> SIGNER
```

---

## 5-Minute Local Sandbox

Validate the complete deposit, webhook notification, offline cold signing, and payout broadcast lifecycle locally without syncing external blockchain nodes — `wallet-cold` embeds a simulated EVM JSON-RPC node and upstream webhook verification sandbox:

### Step 1: Start Infrastructure (JDK 21 · MySQL 8 · Redis · Kafka)

Launch a single-container KRaft Kafka broker if needed:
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

### Step 2: Initialize Schema & Build

```bash
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql -h 127.0.0.1 -u root -p manage < manage_init.sql

mvn clean install
```

### Step 3: Run Automated Closed-Loop Verification

```bash
./start-closed-loop.sh
./verify-closed-loop.sh
```

---

## Upstream Integration Quick Reference

Refer to **[📘 API Reference & Integration Manual (`docs/API.md`)](./docs/API.md)** for full request/response contracts:

1. **Allocate a user deposit address:**
   ```bash
   curl -X POST http://127.0.0.1:8099/cold/address/allocate \
     -H "Content-Type: application/json" \
     -d '{"chainType": "TRX"}'
   ```
2. **Configure signed clearing webhooks on hot wallets:**
   ```properties
   wallet.hook.enabled=true
   wallet.hook.app-id=my-exchange-prod
   wallet.hook.secret=YOUR_256_BIT_HMAC_SHARED_SECRET
   wallet.hook.base-url=http://internal-biz-gateway:9000
   ```
   Hot wallets exchange `HMAC-SHA256` signed `HookEnvelope` payloads with `/hook/deposit/arrive`, `/hook/withdraw/pull`, `/hook/withdraw/push`, and `/hook/withdraw/cancel`. Production-ready verification implementations for **Node.js, Go, Python, and Java** are provided in **[docs/HOOK_SPI.md](./docs/HOOK_SPI.md)**.

---

## Documentation Index

| Document | Scope |
| --- | --- |
| **[📘 docs/API.md](./docs/API.md)** | **API Reference Manual**: Deposit address allocation, clearing webhook contracts, cold wallet Keystore V3 lifecycle, Shamir quorum unlock, 3-mode multi-sig APIs & admin endpoints |
| **[🚀 docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** | **Deployment & Operations Guide**: Subnet isolation topology, automated RSA/secret provisioning script, selective hot-wallet startup, 18-chain RPC checklist, Nginx config & troubleshooting FAQ |
| **[🔌 docs/HOOK_SPI.md](./docs/HOOK_SPI.md)** | **Webhook & SPI Specification**: Canonical signing rules + **Node.js, Go, Python, and Java** signature verification implementations |
| **[🏗️ docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)** | **System Architecture & Data Model**: Layered design, zero-key cryptographic boundaries, sequence diagrams & 9-table MySQL schema dictionary |
| **[🛡️ SECURITY.md](./SECURITY.md)** | **Security Policy**: Built-in cryptographic defenses, production hardening baseline & private vulnerability disclosure |

---

## Roadmap

- [x] Dual RSA-2048 transport envelope + Cold Wallet Keystore V3 (100% zero private keys in DB & hot wallets)
- [x] Language-agnostic `HMAC-SHA256` signed HTTP Webhooks & Java SPI clearing gateway
- [x] 18-mainnet HD derivation, offline cold signing, block scanning, optimistic CAS payout FSM & automated gas-sponsored consolidation
- [x] Full-stack RBAC visual operations & financial auditing control plane (9 core modules)
- [x] Pluggable 3-Mode Multi-Signature & Threshold Custody (`POLICY_QUORUM` + Shamir, `ONCHAIN_MULTISIG`, and `(t,n)` `TSS_MPC`)
- [ ] All-in-one `docker-compose` deployment stack (MySQL + Redis + Kafka + Cold/Hot + Console)
- [ ] Prometheus + Grafana observability & alerting dashboards (block lag, hot-wallet liquidity thresholds, consolidation metrics)
- [ ] Gasless atomic consolidation via `CREATE2` / EIP-7702 pre-computed deposit accounts

---

## Sponsor & Support

If Wallet Central accelerates your custody infrastructure engineering or supports your production operations, consider sponsoring ongoing multi-chain development:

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

Released under the **[MIT License](./LICENSE)**. Digital asset custody carries critical financial responsibility — prior to production deployment, review **[docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** and **[SECURITY.md](./SECURITY.md)**, disable sandbox endpoints (`COLD_SANDBOX_ENABLED=false`), rotate all cryptographic keys, enforce strict network isolation around `wallet-cold`, and perform an independent security audit.

---

<div align="center">
  <b>If Wallet Central benefits your exchange, payment gateway, or Web3 platform, please give it a ⭐ Star on GitHub!</b>
</div>
