<div align="center">

**🌐 English** &nbsp;|&nbsp; **[🇨🇳 简体中文](./README.zh-CN.md)**

<br/>

<img src="./docs/assets/hero-banner.svg" alt="Wallet Central Banner" width="100%" />

<br/>

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.2-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Mainnets](https://img.shields.io/badge/Mainnets-18%20Chains-0EA5E9?style=for-the-badge)](#18-supported-blockchains)
[![Multi-Sig & MPC](https://img.shields.io/badge/Custody-Keystore%20V3%20%2B%203--Mode%20MultiSig-10B981?style=for-the-badge)](#3-multi-sig-modes-switchable-by-config)
[![Kafka](https://img.shields.io/badge/Kafka-Event%20Pipeline-231F20?style=for-the-badge&logo=apachekafka&logoColor=white)](https://kafka.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-F59E0B?style=for-the-badge)](./LICENSE)

<p align="center">
  <b>Self-hosted, open-source multi-chain hot/cold wallet system covering 18 blockchains — deposits, automated gas-sponsored sweeping, withdrawals, and 3 configurable multi-sig / MPC custody modes.</b>
</p>

<p align="center">
  <a href="./docs/API.md"><b>📘 Full API Guide</b></a> ·
  <a href="./docs/DEPLOYMENT.md"><b>🚀 Step-by-Step Deployment</b></a> ·
  <a href="#how-it-works-in-60-seconds">How It Works</a> ·
  <a href="#3-multi-sig-modes-switchable-by-config">3 Multi-Sig Modes</a> ·
  <a href="#operations-console-preview">Console Screenshots</a> ·
  <a href="#5-minute-local-sandbox-no-blockchain-node-needed">5-Min Sandbox</a> ·
  <a href="#sponsor--support">Sponsor</a> ·
  <a href="./README.zh-CN.md"><b>🇨🇳 中文文档</b></a>
</p>

</div>

---

## Why Wallet Central?

When building an exchange, crypto payment checkout, or Web3 app with deposits and withdrawals, teams usually get stuck between two bad options:
- **Expensive Custody SaaS (Fireblocks / Cobo, etc.):** \$2,000+/month minimum fees, volume cuts, and vendor lock-in.
- **Fragile Homegrown Scripts:** Plaintext private keys sitting in config files or databases, missed deposits when RPC nodes hiccup, USDT stuck in user deposit addresses because those addresses have zero ETH/TRX for gas, and months of rewrites for every non-EVM chain.

**Wallet Central gives you a clean, production-structured open-source system that you control 100% on your own servers:**

| What Matters in Production | DIY Wallet Scripts | Commercial Custody SaaS | **Wallet Central (Open Source)** |
| --- | :---: | :---: | :---: |
| **What if the DB is leaked?** | Plaintext keys stolen -> funds gone | 3rd-party vendor | **Zero private keys in MySQL or hot wallets — keys stay locked inside the internal cold wallet** |
| **Multi-Sig & MPC support?** | Rarely | Paid enterprise tier | **All 3 built in (M-of-N Policy Approval, On-Chain Native Multi-Sig, and `(t,n)` MPC), switchable by config** |
| **Supported blockchains** | 1–2 EVM chains | Paid per chain | **18 Mainnets built in (ETH, BSC, TRON, BTC, Solana, Sui, Aptos, TON, XRP, L2s, etc.) — run only the chains you need** |
| **Sweeping USDT without gas?** | Manual gas top-ups | Automated (paid) | **Fully automatic: detects missing gas, sends exact gas from the hot wallet, then sweeps tokens to your cold wallet** |
| **Backend integration** | Tightly coupled | Proprietary SDKs | **Works with any language (Go / Node / Python / PHP / Java) via 4 simple JSON HTTP endpoints** |
| **Local testing** | Needs heavy full nodes | Needs external API keys | **Built-in local simulated chain & webhook stub — test the full deposit/withdrawal loop in 5 minutes** |

---

## How It Works in 60 Seconds

In plain terms, daily operations come down to **4 simple steps**:

1. **Give a User a Deposit Address:** When a user clicks "Deposit", your backend calls `POST /cold/address/allocate` on `wallet-cold` (e.g., `{"chainType": "TRX"}`) and displays the returned address. Only the public address and HD index are saved in MySQL — **never a private key**.
2. **Get Notified When Deposits Arrive:** Hot wallets watch the blockchain 24/7. Once a user transfer reaches the required block confirmations, the wallet credits the sub-account ledger and sends a signed `POST /hook/deposit/arrive` webhook to your backend so you can credit the user's balance.
3. **Automatic Gas Top-Up & Cold Wallet Sweeping:** Whenever a user deposit address accumulates more than your configured threshold (e.g., `10 USDT`), the system checks if that address has enough native gas (`ETH`/`TRX`). If not, the hot wallet automatically sends exact gas first, then sweeps the funds cleanly into your cold wallet collection address.
4. **Automated Cold-Signed Withdrawals:** Hot wallets periodically pull approved payout orders from your backend (`POST /hook/withdraw/pull`), send the **unsigned transaction** to the internal cold wallet (`wallet-cold`) for signing (enforcing multi-sig if enabled), broadcast the signed transaction on-chain, and push the resulting `txHash` back to you (`POST /hook/withdraw/push`).

---

## Core Highlights

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🔐 Zero Private Keys in DB + Cold Wallet Keystore V3</h3>
      <ul>
        <li><b>Database Breach Safe</b>: Neither MySQL nor any of the 18 internet-facing hot wallets store private keys (not plaintext, and not encrypted keys).</li>
        <li><b>One Cold Wallet for All 18 Chains</b>: <code>wallet-cold</code> seals a single HD seed with <code>PBKDF2-HMAC-SHA512</code> (210,000 iterations) + <code>AES-256-GCM</code>, derives keys in RAM only for milliseconds during signing, and supports splitting the master password across multiple partners via <b>Shamir Secret Sharing</b>.</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>⚡ 18 Chains, Run Only What You Need</h3>
      <ul>
        <li><b>One Independent Hot Wallet per Chain</b>: Need only TRON and Ethereum today? Just start <code>wallet-tron</code> and <code>wallet-eth</code>. RPC lag on one chain never slows down another.</li>
        <li><b>Add New Tokens Without Restarting</b>: Want to add a new ERC-20, TRC-20, or SPL token? Just enter its contract address and decimals in the web console — live immediately.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🌊 No Missed Deposits, No Double Payouts</h3>
      <ul>
        <li><b>Kafka Queue + Row-Locked Ledger</b>: Buffers bursty block traffic through Kafka and uses database row locks + optimistic CAS state transitions so concurrent jobs can never double-credit or double-pay.</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔌 Easy Integration in Any Language</h3>
      <ul>
        <li><b>4 Clean JSON Endpoints</b>: Connect Go, Node.js, Python, PHP, or Java backends in 30 minutes with ready-to-copy <code>HMAC-SHA256</code> verification snippets and automatic webhook retries.</li>
      </ul>
    </td>
  </tr>
</table>

---

## 3 Multi-Sig Modes (Switchable by Config)

Choose one global mode (`cold.multisig.mode`) or **mix different modes per blockchain** (`cold.multisig.chain-modes.<CHAIN>`) on the exact same `wallet-cold` server:

| Mode Value | Plain-English Explanation | Extra On-Chain Gas? | Best Use Case |
| --- | --- | :---: | --- |
| **`SINGLE`** *(default)* | **Automated 1-of-1 Signing:** Cold wallet verifies the hot wallet's RSA envelope and signs immediately. | None | Fast, automated daily hot-wallet payouts |
| **`POLICY_QUORUM`** | **Dual-Officer Approval:** Cold wallet holds the payout and creates a pending proposal. At least **M-of-N risk officers** must sign off with their own `Ed25519` keys before the cold wallet signs the transaction. Works on all 18 chains! | **None** | Unified multi-person risk approval across all 18 chains |
| **`ONCHAIN_MULTISIG`** | **Public On-Chain Joint Account:** Uses each blockchain's native multi-sig (Ethereum **Safe** contract, **TRON** account permission multi-sig, **Bitcoin `3...` P2SH** multi-sig, **Sui / Aptos / XRP** native multi-sig). Visible on block explorers. | Standard chain fee | Corporate funds requiring public on-chain multi-sig |
| **`TSS_MPC`** | **MPC Split-Key Threshold Signing:** Splits the key into `N` separate encrypted shard files. Any `M` shards compute partial signatures that combine into a normal signature — **the full private key is never reconstructed, not even in RAM**. | **None** | Institutional custody wanting zero single-point key exposure and zero extra gas |

**Example configuration in `wallet-cold` (`application.properties` or startup args):**
```properties
# Require 2-of-3 approvals by default
cold.multisig.mode=POLICY_QUORUM
cold.multisig.threshold=2
cold.multisig.total-signers=3

# Optional: use different schemes on specific chains at the same time
cold.multisig.chain-modes.ETH=TSS_MPC
cold.multisig.chain-modes.SOL=TSS_MPC
cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
```

---

## Operations Console Preview

Comes with a complete web management console (**[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** + **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)**) for checking balances, configuring token contracts, tracking payouts, retrying failed webhooks, and exporting Excel audit reports:

<table>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>1. 18-Chain Custody Overview &amp; Quick Navigation</b></p>
      <img src="./docs/assets/console-overview.svg" alt="Operations Console Overview" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>2. Live Coin &amp; Token Contract Configuration</b></p>
      <img src="./docs/assets/console-coins.svg" alt="Multi-Chain Coins & Contracts" width="100%" />
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>3. Deposit Tracking &amp; Withdrawal Status Monitor</b></p>
      <img src="./docs/assets/console-deposits-withdrawals.svg" alt="Deposit Clearing & Withdrawal State Machine" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>4. Auto-Sweeping, Gas Top-Ups &amp; One-Click Webhook Retry</b></p>
      <img src="./docs/assets/console-sweeping-webhooks.svg" alt="Auto-Sweeping, Gas Top-Up & Webhook Audit" width="100%" />
    </td>
  </tr>
</table>

---

## The 3 Companion Repositories

| Repository | What It Does | Tech Stack |
| --- | --- | --- |
| **[wallet-central](https://github.com/dhlyf666666/wallet-central)** *(Current)* | **Core Wallet Engine**: Internal cold wallet (`wallet-cold`) + 18 blockchain hot wallets + webhook integration layer | Java 21 · Spring Boot 3.3 · MyBatis-Plus · Kafka · Redis · Web3j · Trident · BouncyCastle |
| **[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** | **Admin Backend API**: Powers ledger queries, token config, payout intervention, multi-sig governance & RBAC permissions | Java 17 (8+ compatible) · Spring Boot 2.5 · Spring Security · MyBatis · Druid · Redis |
| **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)** | **Web Console Frontend**: Visual dashboard for finance, risk, and ops teams | Vue 2.6 · Element UI 2.15 · Vuex · Axios |

---

## 18 Supported Blockchains

| Blockchain | Chain Code | Module | Default Port | Address Format | Supported Assets |
| --- | :---: | --- | :---: | --- | --- |
| **Ethereum** | `ETH` | `wallet-eth` | `8091` | `0x...` | `ETH` + all ERC-20 tokens (USDT, USDC, etc.) |
| **BNB Chain** | `BNB` | `wallet-bsc` | `8092` | `0x...` | `BNB` + all BEP-20 tokens |
| **TRON** | `TRX` | `wallet-tron` | `8093` | `T...` | `TRX` + all TRC-20 tokens (USDT-TRC20, etc.) |
| **Bitcoin** | `BTC` | `wallet-btc` | `8094` | `1...` / Multi-Sig `3...` | Native `BTC` |
| **Solana** | `SOL` | `wallet-sol` | `8106` | Base58 | `SOL` + all SPL tokens |
| **Sui Network** | `SUI` | `wallet-sui` | `8107` | `0x...` (64 hex) | `SUI` + Move coins |
| **Aptos** | `APT` | `wallet-apt` | `8108` | `0x...` (64 hex) | `APT` + Move coins |
| **TON** | `TON` | `wallet-ton` | `8109` | `UQ...` | `TON` + Jettons |
| **XRP Ledger** | `XRP` | `wallet-xrp` | `8110` | `r...` | `XRP` + Issued tokens |
| **Polygon** | `POLYGON` | `wallet-polygon` | `8101` | `0x...` | `POL` + Polygon ERC-20 |
| **Arbitrum One** | `ARB` | `wallet-arb` | `8102` | `0x...` | `ETH` + Arbitrum ERC-20 |
| **Optimism** | `OP` | `wallet-op` | `8103` | `0x...` | `ETH` + OP ERC-20 |
| **Base** | `BASE` | `wallet-base` | `8104` | `0x...` | `ETH` + Base ERC-20 |
| **Avalanche C-Chain** | `AVAX` | `wallet-avax` | `8105` | `0x...` | `AVAX` + ARC-20 |
| **Litecoin** | `LTC` | `wallet-ltc` | `8111` | `L...` / Multi-Sig `M...` | Native `LTC` |
| **Dogecoin** | `DOGE` | `wallet-doge` | `8112` | `D...` | Native `DOGE` |
| **Filecoin** | `FIL` | `wallet-fil` | `8095` | `f1...` | Native `FIL` |
| **Aleo** | `ALEO` | `wallet-aleo` | `8096` | `aleo1...` | Native `ALEO` |

---

## System Architecture

```mermaid
flowchart TB
    subgraph Upstream["Your Business Backend (Exchange / Payment Checkout / Web3 App)"]
        BIZ["Orders & User Balances"]
    end

    subgraph HotCluster["Hot Wallet Zone (Zero Private Keys · Block Scanning & Broadcast Only)"]
        HOOK["Business Webhooks / Java SPI"]
        CORE["Clearing Core (Crediting · Payout Scheduling · Gas Top-Up & Auto-Sweeping)"]
        WORKERS["18 Independent Hot Wallets (Start Only the Chains You Use)"]
    end

    subgraph Middleware["Infrastructure"]
        KAFKA[("Apache Kafka")]
        REDIS[("Redis Cache & Locks")]
        MYSQL[("MySQL Ledger (Zero Keys)")]
    end

    subgraph ColdZone["Internal Cold Wallet Zone (No Public Internet · Hot-Wallet Allowlist Only)"]
        VAULT["Cold Wallet Keystore V3 + Shamir Split Unlock"]
        SIGNER["18-Chain Offline Signer (Single / Policy Quorum / On-Chain MultiSig / MPC)"]
    end

    subgraph AdminConsole["Web Operations Console"]
        ADMIN["wallet-central-admin"]
        VUE["wallet-central-admin-vue"]
    end

    RPC(("Blockchain RPC Nodes"))

    BIZ <-->|"Deposit Webhooks / Payout Pull & Hash Callback"| HOOK
    HOOK <--> CORE
    CORE <--> WORKERS
    WORKERS <--> KAFKA
    WORKERS <--> REDIS
    CORE <--> MYSQL
    WORKERS -->|"1. Unsigned Tx + Public Address (Dual-RSA Encrypted)"| SIGNER
    SIGNER <-->|"2. Check Policy & Sign"| VAULT
    SIGNER -->|"3. Return Signed Raw Tx Bytes Only"| WORKERS
    SIGNER -->|"Save Public Address Only"| MYSQL
    WORKERS <-->|"Scan Blocks & Broadcast"| RPC
    VUE <--> ADMIN
    ADMIN <--> MYSQL
    ADMIN <--> SIGNER
```

---

## 5-Minute Local Sandbox (No Blockchain Node Needed)

Want to see the full deposit-to-withdrawal loop run on your laptop right now without syncing a blockchain node or signing up for RPC API keys? `wallet-cold` includes a local EVM simulator and test script:

### Step 1: Make Sure MySQL 8, Redis, and Kafka Are Running

Quick one-liner to start Kafka via Docker if needed:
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

### Step 2: Import Database Tables & Build

```bash
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql -h 127.0.0.1 -u root -p manage < manage_init.sql

mvn clean install
```

### Step 3: Run the End-to-End Closed Loop

```bash
./start-closed-loop.sh
./verify-closed-loop.sh
```

---

## Quick Business Integration

See **[📘 Full API & Integration Guide (`docs/API.md`)](./docs/API.md)** for copy-paste `curl` commands and payload examples. At a glance:

1. **Allocate a new deposit address for a user:**
   ```bash
   curl -X POST http://127.0.0.1:8099/cold/address/allocate \
     -H "Content-Type: application/json" \
     -d '{"chainType": "TRX"}'
   ```
2. **Point hot wallet webhooks at your backend:**
   ```properties
   wallet.hook.enabled=true
   wallet.hook.app-id=my-app
   wallet.hook.secret=replace-with-your-random-hmac-secret
   wallet.hook.base-url=http://your-internal-backend:9000
   ```
   The wallet sends `HMAC-SHA256` signed JSON envelopes (`appId`, `chain`, `eventType`, `timestamp`, `nonce`, `sign`, `data`) to `/hook/deposit/arrive`, `/hook/withdraw/pull`, `/hook/withdraw/push`, and `/hook/withdraw/cancel`. Ready-to-use verification code for **Node.js, Go, Python, and Java** is in **[docs/HOOK_SPI.md](./docs/HOOK_SPI.md)**.

---

## Documentation Guide

| Document | What's Inside |
| --- | --- |
| **[📘 docs/API.md](./docs/API.md)** | **Full API Reference**: Address allocation, deposit/withdrawal webhooks, cold wallet init/unlock/lock, Shamir split unlock, 3-mode multi-sig APIs & admin endpoints |
| **[🚀 docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** | **Step-by-Step Deployment Guide**: Docker setup, one-click secret generator script, cold/hot wallet startup, 18-chain RPC checklist, Nginx console config & troubleshooting FAQ |
| **[🔌 docs/HOOK_SPI.md](./docs/HOOK_SPI.md)** | **Webhook Integration Guide**: Payload specs + copy-paste **Node.js, Go, Python, and Java** signature verification code |
| **[🏗️ docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)** | **Architecture & Database Dictionary**: Plain-language security model, flowcharts, and all 9 MySQL financial tables explained |
| **[🛡️ SECURITY.md](./SECURITY.md)** | **Production Security Checklist**: Pre-launch hardening baseline & private vulnerability reporting |

---

## Roadmap

- [x] Dual RSA-2048 transport encryption + Keystore V3 cold wallet (100% zero private keys in DB & hot wallets)
- [x] Language-agnostic `HMAC-SHA256` signed HTTP Webhooks & Java SPI hooks
- [x] 18-chain address derivation, offline signing, block scanning, payout FSM & automated gas-sponsored sweeping
- [x] Visual RBAC operations & financial auditing console (9 core modules)
- [x] Pluggable 3-Mode Multi-Signature & Threshold Custody (`POLICY_QUORUM` + Shamir, `ONCHAIN_MULTISIG`, and `(t,n)` `TSS_MPC`)
- [ ] All-in-one `docker-compose` deployment stack (MySQL + Redis + Kafka + Cold/Hot + Console)
- [ ] Prometheus + Grafana monitoring dashboards (block lag, low hot-wallet balance alerts, sweep metrics)
- [ ] Gasless atomic sweeping via `CREATE2` / EIP-7702 pre-computed deposit accounts

---

## Sponsor & Support

If Wallet Central saves your team months of multi-chain wallet engineering or powers your business, consider sponsoring ongoing maintenance:

- **Network:** `TRON (TRC-20 / TRX)` *(TRON network assets only, e.g., USDT-TRC20 / TRX)*
- **Address:**

```text
TAyjKbXhFkoiX3LfXjXXyiYJvs6tsq9uzu
```

<div align="center">
  <img src="./docs/assets/sponsor-tron.png" alt="TRON Sponsor QR Code" width="260" />
</div>

---

## License & Security Notice

Released under the **[MIT License](./LICENSE)**. Before managing real funds in production, follow **[docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** and **[SECURITY.md](./SECURITY.md)** — disable the local test sandbox (`COLD_SANDBOX_ENABLED=false`), generate fresh secrets, and isolate `wallet-cold` on an internal network.

---

<div align="center">
  <b>If Wallet Central helps your project, please give it a ⭐ Star on GitHub!</b>
</div>
