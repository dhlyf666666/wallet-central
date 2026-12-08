<div align="center">

<img src="./docs/assets/hero-banner.svg" alt="Wallet Central Banner" width="100%" />

<br/>

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.2-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Mainnets](https://img.shields.io/badge/Mainnets-18%20Chains-0EA5E9?style=for-the-badge)](#18-条主流公链支持矩阵)
[![Cold Enclave](https://img.shields.io/badge/Cold%20Vault-Air--Gap%20Ready-10B981?style=for-the-badge)](./docs/ARCHITECTURE.md)
[![Kafka](https://img.shields.io/badge/Kafka-Event%20Pipeline-231F20?style=for-the-badge&logo=apachekafka&logoColor=white)](https://kafka.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-F59E0B?style=for-the-badge)](./LICENSE)

<p align="center">
  <b>把交易所级「冷热分离 · 多链扫块 · 自动归集 · 提现清结算」底座完整开源，100% 自主掌控你的数字资产基础设施。</b>
</p>

<p align="center">
  <a href="#为什么选择-wallet-central">为什么选择我们</a> ·
  <a href="#18-条主流公链支持矩阵">18 链矩阵</a> ·
  <a href="#全景架构与安全模型">全景架构</a> ·
  <a href="#5-分钟零节点沙箱体验">5 分钟极速体验</a> ·
  <a href="#30-秒对接你的业务系统">业务钩子接入</a> ·
  <a href="./docs/DEPLOYMENT.md">生产部署手册</a>
</p>

</div>

---

## 为什么选择 Wallet Central？

搭建一套生产可用的多链充提系统，往往面临两难：
- **商业托管 SaaS（Fireblocks / Cobo 等）**：动辄每月数千美金起步 + 流水抽成，核心账本与风控黑盒受制于人；
- **自研简易热钱包脚本**：明文私钥直接躺在公网服务器配置文件里、RPC 抖动导致漏扫丢单、ERC-20/TRC-20 碎片地址缺 Gas 无法归集、每接一条异构链（Solana / Sui / TON）都要推倒重写。

**Wallet Central** 为你提供**第三种选择**——一套经过工程化锤炼、**冷热物理/逻辑隔离、支持 18 条主流公链、零私有黑盒依赖**的开源企业级钱包清结算引擎：

| 对比维度 | 传统单机热钱包脚本 | 商业托管 SaaS | **Wallet Central (本项目)** |
| --- | :---: | :---: | :---: |
| **私钥安全性** | 明文落盘，单点失陷即归零 | 第三方分片托管 | **内存 `AES-256` 保险箱 + 双向 `RSA-2048` 离线冷签，磁盘零明文私钥** |
| **多链覆盖广度** | 仅支持单一 EVM 链 | 多链（按链计费） | **原生内置 18 条主流公链（EVM L1/L2 + SOL + Move + TON + UTXO + XRPL）** |
| **漏单与并发防护** | 轮询易丢块、并发入账易双花 | 平台托管 | **Kafka 三级削峰流水线 + Redisson 分布式锁 + `FOR UPDATE` 行锁幂等账本** |
| **碎片资金归集** | 需人工手动打 Gas 归集 | 自动（收取服务费） | **全自动阈值归集 + 代币地址缺 Gas 自动补给与 `fee_transfer` 审计台账** |
| **本地联调门槛** | 需挂载重型公链节点 | 需申请测试网 API Key | **内置本地 EVM RPC 模拟节点与回调验签沙箱，5 分钟零外部节点跑通全闭环** |
| **拥有成本与自主权** | 维护成本极高 | \$2,000+ / 月 | **MIT 协议 100% 免费开源，代码与密钥完全私有化部署** |

---

## 四大核心架构亮点

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🔐 真·冷热密钥隔离与双曲线冷签</h3>
      <ul>
        <li><b>主密钥仅驻内存</b>：冷钱包 <code>wallet-cold</code> 启动后由管理员注入主口令派生 <code>AES-256</code> 密钥，数据库仅存 <code>AES:...</code> 密文。</li>
        <li><b>双向 RSA-2048 信封</b>：热钱包请求经「热端私钥签名 + 冷端公钥加密 + BCrypt 摘要」三重保护，防篡改、防伪造请求源。</li>
        <li><b>双椭圆曲线全覆盖</b>：同时内置 <code>secp256k1</code> 与 <code>Ed25519</code> 离线交易构造器，热端永远接触不到用户明文私钥。</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>⚡ 18 条主流公链单链单进程水平扩展</h3>
      <ul>
        <li><b>零干扰隔离部署</b>：每条公链均为独立 Spring Boot Worker，单链 RPC 拥堵或升级绝不波及其他公链出入金。</li>
        <li><b>通用 EVM 内核</b>：提炼 <code>wallet-evm-core</code>，新增任意 EIP-155 兼容 L1/L2 公链仅需 10 行配置，零重复业务代码。</li>
        <li><b>异构链深度适配</b>：内置 Solana 空 Slot 容错、TRON 带宽/能量动态评估、XRPL <code>delivered_amount</code> 假充值防御。</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🌊 金融级事件清结算与自动归集</h3>
      <ul>
        <li><b>三级 Kafka 异步流水线</b>：<code>block_number</code> → <code>tx</code> → <code>deposit</code> 逐级解耦，轻松应对高并发出块峰值。</li>
        <li><b>可追溯复式分户账</b>：每笔充值与归集自动写入 <code>account</code> 分户余额与 <code>account_transaction</code> 账变流水，账实严格对齐。</li>
        <li><b>智能 Gas 补给归集</b>：自动识别缺主链币的代币充值地址，由热钱包精准派发手续费后再完成归集闭环。</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔌 30 秒无感嵌入任意上游业务</h3>
      <ul>
        <li><b>双模式 Hook SPI</b>：标准封装 <code>DepositArrivalHook</code>（充值到账推送）与 <code>WithdrawLifecycleHook</code>（提现拉取/回推/撤销）。</li>
        <li><b>开箱签名 Webhook</b>：内置 <code>HMAC-SHA256</code> + 时间戳 + 随机 Nonce 防重放 HTTP 回调，对接任何语言后端（Go / Node / Python / PHP / Java）。</li>
        <li><b>全栈可视化控制台</b>：配套前后端分离运维后台，9 大审计视图 + 异常通知一键重推。</li>
      </ul>
    </td>
  </tr>
</table>

### 典型适用场景

> **数字资产交易所 (CEX) 充提清结算底座** · **Web3 跨境支付网关与商户收单系统 (Crypto Pay)** · **链游 / NFT 平台中心化托管账本** · **量化机构与企业财务多链资金归集中心**

---

## 全栈生态仓库

整个开源生态由 **3 个协同仓库**组成，共享同一套严谨的账务模型：

| 仓库 | 定位 | 核心技术栈 |
| --- | --- | --- |
| **[wallet-central](https://github.com/dhlyf666666/wallet-central)** *(当前仓库)* | **18 链热钱包引擎 + 冷钱包离线签名隔离区 + Hook SPI** | Java 21 · Spring Boot 3.3 · MyBatis-Plus · Kafka · Redisson · Web3j · Trident · BouncyCastle |
| **[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** | **运维管理与财务审计后端（9 大账务接口 + 细粒度 RBAC）** | Java 17 (兼容 8) · Spring Boot 2.5 · Spring Security · MyBatis · Druid · Redis |
| **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)** | **可视化运营工作台前端（全链资产大盘 + 报表导出）** | Vue 2.6 · Element UI 2.15 · Vuex · Axios |

---

## 18 条主流公链支持矩阵

| 生态阵营 | 公链代号 | 部署模块 | 默认端口 | 离线签名算法 | 地址派生格式 | 主链币 & 代币标准 |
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

## 全景架构与安全模型

```mermaid
flowchart TB
    subgraph Upstream["上游业务层 (你的交易所 / 支付收单 / Web3 应用)"]
        BIZ["订单中心 / 账务核心服务"]
    end

    subgraph HotCluster["热钱包工作区 Subnet A (仅负责扫链 · 状态编排 · 原始交易广播)"]
        HOOK["业务钩子网关 (Hook SPI)<br/>DepositArrivalHook · WithdrawLifecycleHook"]
        CORE["清结算内核 (wallet-service & wallet-evm-core)<br/>悲观行锁入账 · 提现状态机 · 碎片归集 · Gas 自动补给 · 失败指数退避重试"]
        WORKERS["18 条独立公链 Worker 进程集群<br/>ETH · BNB · POLYGON · ARB · OP · BASE · AVAX<br/>SOL · SUI · APT · TON · TRX · XRP · BTC · LTC · DOGE · FIL · ALEO"]
    end

    subgraph Middleware["高可用状态与消息底座"]
        KAFKA[("Apache Kafka<br/>block_number → tx → deposit")]
        REDIS[("Redis & Redisson<br/>增量地址池缓存 / 分布式锁")]
        MYSQL[("MySQL 8.0<br/>9 张核心账务与审计表")]
    end

    subgraph ColdZone["冷钱包安全隔离区 Subnet B (禁公网出站 · 仅开放内网白名单)"]
        VAULT["内存主密钥保险箱<br/>(In-Memory AES-256 Key Vault)"]
        SIGNER["18 链密钥派生 & 离线交易签名器<br/>(secp256k1 + Ed25519)"]
    end

    subgraph AdminConsole["可视化运营与风控后台"]
        ADMIN["wallet-central-admin"]
        VUE["wallet-central-admin-vue"]
    end

    RPC(("18 条公链节点<br/>JSON-RPC / REST / gRPC"))

    BIZ <-->|"HMAC-SHA256 签名 Webhook / Spring SPI"| HOOK
    HOOK <--> CORE
    CORE <--> WORKERS
    WORKERS <--> KAFKA
    WORKERS <--> REDIS
    CORE <--> MYSQL
    WORKERS -->|"① 双层 RSA-2048 + BCrypt 加密待签参数"| SIGNER
    SIGNER <-->|"② 内存实时解密 AES 密文私钥"| VAULT
    SIGNER -->|"③ 仅返回已签名 Raw Tx Hex / Base64"| WORKERS
    SIGNER -->|"AES:... 密文私钥落盘"| MYSQL
    WORKERS <-->|"区块拉取 & 广播上链"| RPC
    VUE <--> ADMIN
    ADMIN <--> MYSQL
    ADMIN <--> REDIS
```

---

## 5 分钟零节点沙箱体验

无需同步几百 GB 的区块链节点，也无需注册任何第三方 RPC API Key——`wallet-cold` 内置了**本地 EVM JSON-RPC 模拟链**与**上游财务回调验签桩**，让你在笔记本上 5 分钟跑通完整企业级充提归集闭环：

### Step 1：准备基础中间件（JDK 21 · MySQL 8 · Redis · Kafka）

若本地尚未运行 Kafka，一条 Docker 命令启动轻量 KRaft 单容器：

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

### Step 2：初始化账务数据库并全量编译

```bash
# 1. 创建数据库并导入 9 张核心账务表 + 18 条主链原生币配置
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql -h 127.0.0.1 -u root -p manage < manage_init.sql

# 2. 编译全部 25 个模块并自动运行 18 链密码学离线签名单元测试
mvn clean install
```

### Step 3：一键启动冷热闭环并执行端到端回归验收

```bash
./start-closed-loop.sh
./verify-closed-loop.sh
```

你将直接看到全链路自动化验收通过输出：

```text
[1/6] 向冷钱包申请分配加密充值地址 ...         ✔ 已生成 EIP-55 地址 (AES-256 密文落库)
[2/6] 模拟用户向充值地址链上转入 1.50 ETH ...  ✔ 交易已打包出块
[3/6] 验证 Kafka 三级扫链入账与分户账变 ...    ✔ deposit & account_transaction 入账成功
[4/6] 验证充值到账 HMAC-SHA256 Webhook 投递 ... ✔ 上游验签通过，notify status=1
[5/6] 模拟上游提交提现单并触发增量拉取 ...     ✔ 热钱包自动拉取 SAVED -> PENDING
[6/6] 验证双层 RSA 冷签广播与链上哈希回推 ...  ✔ 已广播上链并回推 status=3 (PUSHED)
```

---

## 30 秒对接你的业务系统

无需引入任何私有 RPC 客户端 Jar 包，任选一种方式即可把钱包引擎嵌入你的核心业务（完整协议字段与多语言验签示例详见 **[docs/HOOK_SPI.md](./docs/HOOK_SPI.md)**）：

### 方式 A：跨语言 HTTP 签名 Webhook（零 Java 代码开发）

在热钱包 `application.properties` 中填入你的业务回调地址与 HMAC 密钥：

```properties
wallet.hook.enabled=true
wallet.hook.app-id=my-exchange-prod
wallet.hook.secret=replace-with-your-256bit-hmac-secret
wallet.hook.base-url=https://internal-api.your-domain.com/wallet-hooks
```

当链上检测到用户充值或提现广播完成时，Wallet Central 会自动携带 `X-Wallet-AppId`、`X-Wallet-Timestamp`、`X-Wallet-Nonce`、`X-Wallet-Signature` 请求头向你的服务发起幂等回调，失败自动指数退避重试。

### 方式 B：Java / Spring 进程内原生 SPI 扩展

如果你的业务采用 Dubbo / gRPC / RocketMQ，只需注册 `@Primary` Bean 覆盖默认钩子即可：

```java
@Component
@Primary
public class ExchangeDepositHook implements DepositArrivalHook {
    @Override
    public HookDispatchResult onDepositArrived(DepositArrivalHookPayload payload) {
        // 直接调用你现有的账务上分 RPC 或投递内部 MQ
        ledgerRpcClient.creditUserDeposit(payload.getTxHash(), payload.getToAddress(), payload.getAmount());
        return HookDispatchResult.ok("CREDITED");
    }
}
```

---

## 工程模块全景

```text
wallet-central/
├── wallet-model/          # 领域模型、18 链枚举 (Chain)、多链冷签载荷、双层 RSA 信封与 Hook 验签协议
├── wallet-dao/            # MyBatis-Plus 实体、Mapper (含 FOR UPDATE 悲观锁账变) 与动态数据源
├── wallet-support/        # Redis、Redisson 分布式锁与编程式动态 Kafka 消费者容器
├── wallet-service/        # 清结算核心（入账、提现状态机、自动归集、Gas 补给、Hook SPI 默认实现）
├── wallet-evm-core/       # 通用 EVM L1/L2 自动装配引擎（零样板代码扩展任意 EVM 兼容链）
├── wallet-cold/           # 冷钱包安全隔离服务（内存密钥箱、18 链地址生成、secp256k1/Ed25519 离线签名、本地沙箱）
├── wallet-eth/            # Ethereum & ERC-20 热钱包 Worker
├── wallet-bsc/            # BNB Smart Chain & BEP-20 热钱包 Worker
├── wallet-polygon/        # Polygon PoS (ChainId 137) 热钱包 Worker
├── wallet-arb/            # Arbitrum One (ChainId 42161) 热钱包 Worker
├── wallet-op/             # Optimism Mainnet (ChainId 10) 热钱包 Worker
├── wallet-base/           # Base Mainnet (ChainId 8453) 热钱包 Worker
├── wallet-avax/           # Avalanche C-Chain (ChainId 43114) 热钱包 Worker
├── wallet-sol/            # Solana & SPL Token 热钱包 Worker
├── wallet-sui/            # Sui Network & Move Coin 热钱包 Worker
├── wallet-apt/            # Aptos & Move Coin 热钱包 Worker
├── wallet-ton/            # The Open Network (Wallet V4R2 & Jettons) 热钱包 Worker
├── wallet-tron/           # TRON & TRC-20 热钱包 Worker（含带宽/能量动态检测）
├── wallet-xrp/            # XRP Ledger 热钱包 Worker（含 Partial Payment 防护）
├── wallet-btc/            # Bitcoin UTXO 热钱包 Worker
├── wallet-ltc/            # Litecoin UTXO 热钱包 Worker
├── wallet-doge/           # Dogecoin UTXO 热钱包 Worker
├── wallet-fil/            # Filecoin 热钱包 Worker（CBOR & Blake2b-256）
├── wallet-aleo/           # Aleo ZK 热钱包 Worker
└── docs/                  # 深度架构、Hook SPI 协议文档与生产安全加固手册
```

---

## 演进路线图 (Roadmap)

- [x] 冷热分离双层 RSA-2048 信封 + 内存 `AES-256` 主密钥保险箱
- [x] 可插拔上下游清结算业务钩子（`HMAC-SHA256` Webhook + Java SPI）
- [x] 18 条主流公链地址派生、离线签名、扫块入账、提现广播与自动归集全覆盖
- [x] 前后端分离可视化运营审计控制台（9 大核心账务视图）
- [ ] `docker-compose` 一键全栈容器化编排（MySQL + Redis + Kafka + Cold/Hot + Console）
- [ ] Prometheus + Grafana 实时可观测性大盘（各链扫块延迟、热钱包余额水位告警、归集成功率）
- [ ] 基于 EIP-7702 / `CREATE2` 预计算地址的免垫付 Gas 原子归集
- [ ] TSS / MPC 门限签名冷钱包多签审批插件

---

## 深度文档导航

| 文档 | 内容摘要 |
| --- | --- |
| **[docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)** | 模块分层设计、冷热密码学信任边界、充提归集完整时序图与 9 张核心数据表字典 |
| **[docs/HOOK_SPI.md](./docs/HOOK_SPI.md)** | 充值到账回调、提现增量拉取、上链状态回推报文规范与签名校验指南 |
| **[docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** | 生产子网隔离拓扑、OpenSSL 密钥对生成、内存主密钥解锁与 18 链 RPC 参数核对表 |
| **[SECURITY.md](./SECURITY.md)** | 生产资产安全红线、威胁模型说明与漏洞负责任披露流程 |
| **[CONTRIBUTING.md](./CONTRIBUTING.md)** | 新公链扩展规范、分支提交约定与本地回归测试指南 |

---

## 参与贡献与开源协议

欢迎提交 Issue、新公链适配器或安全改进 PR！在开始编码前请先阅读 **[CONTRIBUTING.md](./CONTRIBUTING.md)**。

本项目基于 **[MIT License](./LICENSE)** 开源。数字资产托管关乎核心资金安全，在部署至生产环境管理真实资产前，请务必详读 **[SECURITY.md](./SECURITY.md)**，严格落实冷钱包网络隔离并执行独立安全审计。

---

<div align="center">
  <b>如果 Wallet Central 对你的交易所、支付网关或 Web3 项目有帮助，欢迎点亮右上角 ⭐ Star 支持项目持续演进！</b>
</div>
