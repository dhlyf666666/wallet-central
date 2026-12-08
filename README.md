<div align="center">

# Wallet Central

**企业级开源多链中心化冷热钱包托管与清结算引擎**  
*Enterprise Multi-Chain Hot/Cold Wallet Custody, Clearing & Offline Signing Engine*

[![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.2-6DB33F?style=flat-square&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Blockchains](https://img.shields.io/badge/Blockchains-18%20Mainnets-1E90FF?style=flat-square)](#支持公链与密码学矩阵)
[![Cryptography](https://img.shields.io/badge/Curves-secp256k1%20%26%20Ed25519-8A2BE2?style=flat-square)](./docs/ARCHITECTURE.md)
[![Kafka](https://img.shields.io/badge/Apache%20Kafka-Event%20Driven-231F20?style=flat-square&logo=apachekafka&logoColor=white)](https://kafka.apache.org/)
[![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)](./LICENSE)

[核心特性](#核心特性) •
[18 链支持矩阵](#支持公链与密码学矩阵) •
[系统架构](#系统架构) •
[5 分钟快速开始](#快速开始5-分钟本地闭环体验) •
[Hook SPI 接入](./docs/HOOK_SPI.md) •
[生产部署指南](./docs/DEPLOYMENT.md) •
[安全策略](./SECURITY.md)

</div>

---

## 项目概述

**Wallet Central** 是一套面向数字资产交易所、加密支付网关与 Web3 机构托管场景的**多链中心化冷热钱包清结算系统**。

系统采用**冷热密钥物理/逻辑隔离**与 **Kafka 三级异步事件流水线**，原生覆盖 **18 条主流公链**的主链币及合约代币（ERC-20 / BEP-20 / TRC-20 / SPL Token / Move Coin / Jettons），提供从**充值地址派生、链上扫块入账、提现自动拉取与离线签名广播、碎片资金自动归集、Gas 动态补给**到**上下游签名业务钩子（HMAC-SHA256 Webhook / Java SPI）**的完整生产闭环。

### 生态仓库矩阵

| 仓库 | 角色定位 | 技术栈 |
| --- | --- | --- |
| **[wallet-central](https://github.com/dhlyf666666/wallet-central)** | **核心引擎 & 冷钱包（当前仓库）** | Java 21 · Spring Boot 3.3 · MyBatis-Plus · Kafka · Redisson · Web3j · Trident · BouncyCastle |
| **[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** | **运维管理控制台后端** | Java 17 (兼容 8) · Spring Boot 2.5 · Spring Security · MyBatis · Druid · Redis |
| **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)** | **运维管理控制台前端** | Vue 2.6 · Element UI 2.15 · Vuex · Axios |

---

## 核心特性

- **18 条主流公链全生态覆盖（单链单进程水平扩展）**
  - **EVM L1 & L2（7 条）**：`ETH`、`BNB`、`POLYGON`、`ARB`、`OP`、`BASE`、`AVAX` 主链币及 ERC-20 / BEP-20 标准代币，基于 `wallet-evm-core` 统一内核驱动，新增任意 EVM 兼容链零样板代码。
  - **高性能异构公链（5 条）**：`SOL`（Solana + SPL Token）、`TRX`（TRON + TRC-20 带宽/能量管理）、`SUI`（Sui Move Coin）、`APT`（Aptos Move Coin）、`TON`（Wallet V4R2 + Jettons）。
  - **UTXO、支付清算与存储/ZK 公链（6 条）**：`BTC`、`LTC`、`DOGE`、`XRP`（内置 `delivered_amount` 防部分支付假充值保护）、`FIL`、`ALEO`。
- **冷热隔离与双椭圆曲线离线签名（`secp256k1` + `Ed25519`）**
  - **冷钱包隔离区（`wallet-cold`）**：签名主密钥仅驻留内存（经 `SHA-256` 派生 `AES-256` 密钥），数据库仅落盘 `AES:...` 密文；冷热交互采用 **RSA-2048 双层非对称信封 + BCrypt 参数摘要**，杜绝请求伪造与明文私钥外泄。
  - **热钱包工作区（`wallet-<chain>`）**：仅负责区块扫描、回执校验、提现编排与已签名原始交易广播，宿主机磁盘支持零明文私钥部署。
- **高吞吐三级异步扫链流水线**
  - 基于 `Redis` 块高游标 + `Redisson` 分布式锁 + `Kafka` 三级主题（`{chain}_block_number` → `{chain}_tx` → `{chain}_deposit`）解耦出块抓取、交易回执核验与 `SELECT ... FOR UPDATE` 悲观锁幂等入账。
- **可插拔上下游业务钩子（Hook SPI & Signed Webhook）**
  - 标准抽象 `DepositArrivalHook`（充值到账通知）与 `WithdrawLifecycleHook`（提现拉取、哈希回推、异常撤销），开箱支持 **HMAC-SHA256 签名 HTTP Webhook**、**自定义 Spring Bean SPI** 与 **本地无外部依赖闭环模式**。
- **自动化碎片资金归集与 Gas 补给**
  - 自动扫描达到 `min_collect_amount` 阈值的充值分户；当合约代币地址缺乏主链 Gas 时，由热钱包自动派发手续费并记录 `fee_transfer` 审计台账。
- **内置本地联调沙箱**
  - `wallet-cold` 内置轻量级 EVM JSON-RPC 模拟节点与上游业务回调验签桩，无需同步数百 GB 区块链全节点即可在 5 分钟内跑通端到端充提归集验收。

---

## 支持公链与密码学矩阵

| 生态体系 | 公链代号 | 独立服务模块 | 默认端口 | 曲线与离线签名协议 | 地址编码格式 | 代币标准支持 |
| --- | --- | --- | :---: | --- | --- | --- |
| **Ethereum** | `ETH` | `wallet-eth` | `8091` | ECDSA `secp256k1` (EIP-155 RLP) | EIP-55 `0x...` | ERC-20 |
| **BNB Chain** | `BNB` | `wallet-bsc` | `8092` | ECDSA `secp256k1` (EIP-155 RLP) | EIP-55 `0x...` | BEP-20 |
| **Polygon PoS** | `POLYGON` | `wallet-polygon` | `8101` | ECDSA `secp256k1` (`chainId=137`) | EIP-55 `0x...` | Polygon ERC-20 |
| **Arbitrum One** | `ARB` | `wallet-arb` | `8102` | ECDSA `secp256k1` (`chainId=42161`) | EIP-55 `0x...` | Arbitrum ERC-20 |
| **Optimism** | `OP` | `wallet-op` | `8103` | ECDSA `secp256k1` (`chainId=10`) | EIP-55 `0x...` | OP ERC-20 |
| **Base Mainnet** | `BASE` | `wallet-base` | `8104` | ECDSA `secp256k1` (`chainId=8453`) | EIP-55 `0x...` | Base ERC-20 |
| **Avalanche C** | `AVAX` | `wallet-avax` | `8105` | ECDSA `secp256k1` (`chainId=43114`) | EIP-55 `0x...` | ARC-20 (ERC-20) |
| **Solana** | `SOL` | `wallet-sol` | `8106` | `Ed25519` (`Compact-u16` Wire) | 32-byte Base58 | SPL Token (`TransferChecked`) |
| **Sui Network** | `SUI` | `wallet-sui` | `8107` | `Ed25519` (`Blake2b-256` Intent) | 32-byte `0x...` | Sui Move Coin |
| **Aptos** | `APT` | `wallet-apt` | `8108` | `Ed25519` (BCS RawTransaction) | 32-byte `0x...` | Aptos Move Coin |
| **TON** | `TON` | `wallet-ton` | `8109` | `Ed25519` (Wallet V4R2 BOC) | CRC16 Base64Url `UQ...` | TEP-74 Jettons |
| **TRON** | `TRX` | `wallet-tron` | `8093` | ECDSA `secp256k1` (Protobuf) | Base58Check `T...` | TRC-20 |
| **XRP Ledger** | `XRP` | `wallet-xrp` | `8110` | ECDSA `secp256k1` (`STX\0` SHA-512Half) | XRPL Base58 `r...` | XRPL Issued IOU |
| **Bitcoin** | `BTC` | `wallet-btc` | `8094` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `1...` | Native UTXO |
| **Litecoin** | `LTC` | `wallet-ltc` | `8111` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `L...` (`0x30`) | Native UTXO |
| **Dogecoin** | `DOGE` | `wallet-doge` | `8112` | ECDSA `secp256k1` (Double-SHA256) | P2PKH `D...` (`0x1E`) | Native UTXO |
| **Filecoin** | `FIL` | `wallet-fil` | `8095` | ECDSA `secp256k1` (CBOR + Blake2b) | `f1...` (Base32) | Native FIL |
| **Aleo** | `ALEO` | `wallet-aleo` | `8096` | SnarkVM Execute Payload | `aleo1...` | Native Credits |

---

## 系统架构

```mermaid
flowchart TB
    subgraph Upstream["上游业务 / 账务系统"]
        BIZ["交易撮合 / 支付网关 / 账务中心"]
    end

    subgraph HotWallet["Wallet Central 热钱包集群 (Java 21 / Spring Boot 3.3)"]
        HOOK["业务钩子层 (Hook SPI)<br/>DepositArrivalHook · WithdrawLifecycleHook"]
        SVC["清结算核心 (wallet-service & wallet-evm-core)<br/>幂等入账 · 提现状态机 · 自动归集 · Gas 补给 · 失败重试"]
        WORKERS["18 条独立公链 Worker 进程<br/>ETH · BNB · POLYGON · ARB · OP · BASE · AVAX<br/>SOL · SUI · APT · TON · TRX · XRP · BTC · LTC · DOGE · FIL · ALEO"]
    end

    subgraph Infra["基础设施层"]
        KAFKA[("Apache Kafka<br/>block_number / tx / deposit")]
        REDIS[("Redis & Redisson<br/>地址合约缓存 / 分布式锁")]
        MYSQL[("MySQL 8.0<br/>账本与审计持久化")]
    end

    subgraph ColdEnclave["冷钱包安全隔离区 (wallet-cold)"]
        VAULT["内存主密钥保险箱<br/>(In-Memory AES-256 Vault)"]
        SIGNER["18 链地址派生与离线签名器<br/>(secp256k1 & Ed25519)"]
    end

    subgraph Console["可视化运维控制台"]
        ADMIN["wallet-central-admin"]
        VUE["wallet-central-admin-vue"]
    end

    CHAIN(("18 条公链节点<br/>JSON-RPC / REST / gRPC"))

    BIZ <-->|"HMAC-SHA256 Signed Webhook / Java SPI"| HOOK
    HOOK <--> SVC
    SVC <--> WORKERS
    WORKERS <--> KAFKA
    WORKERS <--> REDIS
    SVC <--> MYSQL
    WORKERS -->|"RSA-2048 双层加密签名请求"| SIGNER
    SIGNER <--> VAULT
    SIGNER -->|"AES-256 密文私钥落库"| MYSQL
    WORKERS <-->|"区块拉取 & 原始交易广播"| CHAIN
    VUE <--> ADMIN
    ADMIN <--> MYSQL
    ADMIN <--> REDIS
```

---

## 工程模块结构

```text
wallet-central/
├── wallet-model/          # 领域模型、18 链枚举 (Chain)、多链冷签载荷、RSA 双层信封与 Hook 验签工具
├── wallet-dao/            # MyBatis-Plus ORM 实体、Mapper (含悲观行锁账变) 与动态数据源配置
├── wallet-support/        # Redis、Redisson 分布式锁与编程式动态 Kafka 消费容器
├── wallet-service/        # 核心清结算服务、StandardChainWorkerAutoConfig 与上下游业务钩子 SPI
├── wallet-evm-core/       # 通用 EVM L1/L2 自动装配引擎（区块扫描、ERC-20 解析、Gas 补给、EIP-155 冷签）
├── wallet-cold/           # 冷钱包隔离服务（内存主密钥箱、18 链地址派生、离线签名、本地 EVM/财务联调桩）
├── wallet-eth/            # Ethereum & ERC-20 热钱包服务
├── wallet-bsc/            # BNB Smart Chain & BEP-20 热钱包服务
├── wallet-polygon/        # Polygon PoS (ChainId 137) 热钱包服务
├── wallet-arb/            # Arbitrum One (ChainId 42161) 热钱包服务
├── wallet-op/             # Optimism Mainnet (ChainId 10) 热钱包服务
├── wallet-base/           # Base Mainnet (ChainId 8453) 热钱包服务
├── wallet-avax/           # Avalanche C-Chain (ChainId 43114) 热钱包服务
├── wallet-sol/            # Solana & SPL Token 热钱包服务
├── wallet-sui/            # Sui Network & Move Coin 热钱包服务
├── wallet-apt/            # Aptos & Move Coin 热钱包服务
├── wallet-ton/            # The Open Network (Wallet V4R2 & Jettons) 热钱包服务
├── wallet-tron/           # TRON & TRC-20 热钱包服务（含带宽/能量评估）
├── wallet-xrp/            # XRP Ledger 热钱包服务（含 Partial Payment 校验）
├── wallet-btc/            # Bitcoin UTXO 热钱包服务
├── wallet-ltc/            # Litecoin UTXO 热钱包服务
├── wallet-doge/           # Dogecoin UTXO 热钱包服务
├── wallet-fil/            # Filecoin 热钱包服务（CBOR & Blake2b-256）
├── wallet-aleo/           # Aleo 热钱包服务
├── manage_init.sql        # 核心账务表 DDL 与 18 条主链原生币种子数据
├── start-closed-loop.sh   # 本地闭环一键启动脚本
├── verify-closed-loop.sh  # 端到端闭环自动化回归测试脚本
└── docs/                  # 架构设计、Hook SPI 协议规范与生产安全部署手册
```

---

## 快速开始（5 分钟本地闭环体验）

### 1. 基础环境要求

- **JDK 21+** 与 **Maven 3.9+**
- **MySQL 8.0+**（默认 `127.0.0.1:3306`）
- **Redis 6.2+**（默认 `127.0.0.1:6379`）
- **Apache Kafka 3.5+**（默认 `127.0.0.1:9092`，推荐使用 KRaft 单容器一键启动）：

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

### 2. 初始化数据库

```bash
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql -h 127.0.0.1 -u root -p manage < manage_init.sql
```

### 3. 全量构建与多链密码学自检

```bash
mvn clean install
```

构建过程会自动运行 `MultiChainColdWalletTest` 与 `HookSpiUnitTest`，校验全部 **18 条公链**的密钥派生、AES-256 内存加解密、双层 RSA 信封离线签名以及 HMAC-SHA256 业务钩子验签。

### 4. 启动本地闭环沙箱并执行端到端验收

```bash
# 启动冷钱包签名服务 (8099) 与 ETH 热钱包引擎 (8091)
./start-closed-loop.sh

# 一键验证：多链地址生成 -> 链上充值检测 -> 到账 Webhook 验签 -> 提现拉取 -> 冷签广播 -> 哈希回推
./verify-closed-loop.sh
```

---

## 上下游业务对接（Hook SPI 简明示例）

无需引入任何私有 RPC 依赖，只需二选一即可将充值入账与提现出金接入你的业务系统（完整报文格式与签名算法详见 **[docs/HOOK_SPI.md](./docs/HOOK_SPI.md)**）：

1. **零代码 HTTP Webhook 模式**（配置 `application.properties`）：
   ```properties
   wallet.hook.enabled=true
   wallet.hook.app-id=exchange-core
   wallet.hook.secret=YOUR_HMAC_SHA256_SECRET
   wallet.hook.base-url=https://finance-internal.example.com/api/wallet-hook
   ```
2. **自定义 Spring Bean SPI 模式**：在业务扩展包中直接注册实现 [`DepositArrivalHook`](./wallet-service/src/main/java/com/dhlyf/walletservice/hook/DepositArrivalHook.java) 或 [`WithdrawLifecycleHook`](./wallet-service/src/main/java/com/dhlyf/walletservice/hook/WithdrawLifecycleHook.java) 接口的 `@Primary` Bean（如对接 Dubbo / gRPC / RocketMQ）。

---

## 文档导航

- **[系统架构与核心数据流设计](./docs/ARCHITECTURE.md)**：分层职责、冷热密码学信任边界、充提归集时序图与 9 张核心账务表字典。
- **[业务钩子接入规范 (Hook SPI & Webhook)](./docs/HOOK_SPI.md)**：充值到账推送、提现增量拉取、状态回推协议与验签代码示例。
- **[生产环境部署与安全加固指南](./docs/DEPLOYMENT.md)**：网络隔离拓扑、RSA-2048 通信密钥生成、内存主密钥解锁与 18 条公链节点配置核对表。
- **[安全策略 (SECURITY.md)](./SECURITY.md)** · **[贡献指南 (CONTRIBUTING.md)](./CONTRIBUTING.md)**

---

## 许可证与免责声明

本项目基于 **[MIT License](./LICENSE)** 开源。数字资产托管涉及高风险资金安全，在将本系统部署于生产环境管理真实资产前，请务必阅读 [SECURITY.md](./SECURITY.md)，严格执行冷热网络隔离并完成独立安全审计。
