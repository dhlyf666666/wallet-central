<div align="center">

**[🌐 English](./README.md)** &nbsp;|&nbsp; **🇨🇳 简体中文**

<br/>

<img src="./docs/assets/hero-banner.svg" alt="Wallet Central Banner" width="100%" />

<br/>

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.2-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Mainnets](https://img.shields.io/badge/Mainnets-18%20Chains-0EA5E9?style=for-the-badge)](#18-条主流公链支持矩阵)
[![Multi-Sig & MPC](https://img.shields.io/badge/Custody-Keystore%20V3%20%2B%203--Mode%20MultiSig-10B981?style=for-the-badge)](#可配置三模式多签与门限托管)
[![Kafka](https://img.shields.io/badge/Kafka-Event%20Pipeline-231F20?style=for-the-badge&logo=apachekafka&logoColor=white)](https://kafka.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-F59E0B?style=for-the-badge)](./LICENSE)

<p align="center">
  <b>企业级开源多链冷热钱包托管与清结算基础设施：覆盖 18 条主流公链充值入账、离线冷签出金、自动 Gas 补给归集与三模式多签/MPC 托管，100% 私有化部署。</b>
</p>

<p align="center">
  <a href="./docs/API.md"><b>📘 API 接口参考手册</b></a> ·
  <a href="./docs/DEPLOYMENT.md"><b>🚀 部署与运维指南</b></a> ·
  <a href="#核心清结算业务闭环">清结算闭环</a> ·
  <a href="#可配置三模式多签与门限托管">三模式多签</a> ·
  <a href="#运营与审计中台界面预览">控制台预览</a> ·
  <a href="#5-分钟本地沙箱验证">5 分钟沙箱</a> ·
  <a href="#赞助与支持">赞助支持</a>
</p>

</div>

---

## 为什么选择 Wallet Central？

构建生产级数字资产充提与托管系统，团队通常面临两难选型：
- **商业托管 SaaS（Fireblocks / Cobo 等）**：高昂的月度固定订阅费与交易流水抽成，核心账务及风控策略受限于第三方平台；
- **自研单机热钱包脚本**：私钥明文驻留公网服务器或业务数据库、RPC 节点抖动易引发漏扫丢单、合约代币充值分户缺乏原生主链币无法自动归集、每拓展一条非 EVM 异构公链（Solana / Sui / Aptos / TON / XRPL）均需重构底层签名与扫块逻辑。

**Wallet Central 提供完整的私有化开源解决方案——集冷热物理/逻辑隔离、18 条主流公链清结算、可配置三模式多签及可视化审计中台于一体：**

| 核心评估维度 | 传统单机热钱包脚本 | 商业托管 SaaS | **Wallet Central (本项目)** |
| --- | :---: | :---: | :---: |
| **密钥托管安全** | 私钥落盘数据库或配置文件，单点失陷即资产归零 | 第三方黑盒托管 | **数据库与热钱包 100% 零私钥；冷钱包采用 Keystore V3 (`PBKDF2` + `AES-256-GCM`) 密封与瞬态内存派生** |
| **多签与门限签名** | 不支持或仅支持单链 | 高阶付费模块 | **原生内置 3 种多签模式（离线策略仲裁多签 / 链上原生多签 / `(t,n)` MPC 门限签名），按配置切换** |
| **公链覆盖广度** | 1~2 条 EVM 链 | 按生态计费 | **内置 18 条主流公链（EVM L1/L2 + Solana + Move + TON + TRON + UTXO + XRPL），支持按需独立部署** |
| **碎片资金归集** | 需人工逐笔补充手续费 | 自动归集（收费） | **全自动阈值归集：自动检测代币分户原生 Gas 水位，由热钱包精准划转手续费后执行归集并记入台账** |
| **上游业务集成** | 强耦合、难以跨语言复用 | 绑定专有 SDK | **标准化 `HMAC-SHA256` 签名 HTTP Webhook 与 Java SPI，跨语言对接任意核心账务系统** |
| **本地联调成本** | 需同步重型区块链全节点 | 需申请外部测试网凭证 | **内置本地模拟 EVM JSON-RPC 节点与回调验签沙箱，5 分钟零外部节点完成端到端闭环回归** |

---

## 核心清结算业务闭环

系统将复杂的异构公链交互收敛为 **4 个标准化业务阶段**：

1. **确定性充值地址分配**：上游业务调用冷钱包 `POST /cold/address/allocate`，按 `BIP-32 / BIP-44 / SLIP-0010` 实时派生用户专属充值地址；MySQL 数据库仅持久化公开地址、HD 派生路径与公钥指纹，**不存储任何明文或密文私钥**。
2. **多级流水线扫块与分户入账**：各公链热钱包通过 `block_number → tx → deposit` 三级 Kafka 队列异步解析链上交易；交易达到安全确认块数后，在单事务内原子写入充值记录、加悲观行锁更新分户余额并向业务系统投递 `HMAC-SHA256` 签名到账通知。
3. **自动 Gas 补给与沉淀资金归集**：归集调度器定时扫描达到最小归集阈值的充值分户；若合约代币（如 `USDT-ERC20` / `USDT-TRC20`）分户缺乏原生主链币手续费，热钱包自动先行划转精准 Gas 补给，确认后将分户资金全额归集至冷钱包归集地址。
4. **离线冷签与提现广播上链**：热钱包按游标增量拉取上游已审核提现单，通过乐观锁状态机抢占防并发双花，使用双层 `RSA-2048` 加密信封将**未签名交易与公开出金地址**发送至内网冷钱包；冷钱包完成单签或多签/门限签名后返回原始签名交易，由热钱包广播上链并回推 `txHash`。

---

## 四大技术架构特性

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🔐 零私钥数据库架构与冷钱包 Keystore V3</h3>
      <ul>
        <li><b>彻底隔离公网风险</b>：MySQL 数据库与全部 18 个热钱包节点<b>均不存储、不传输任何私钥</b>，阻断数据库泄露或公网服务器失陷引发的私钥失窃风险。</li>
        <li><b>单主种子统管 18 链</b>：冷钱包采用 <code>PBKDF2-HMAC-SHA512</code>（210,000 次迭代）+ <code>AES-256-GCM</code> 密封 512-bit 主种子，签名完成后立即清零内存，并支持基于 <b>Shamir 秘密共享</b>的多保管人门限协同解锁。</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>⚡ 单链单进程水平扩展与免重启合约治理</h3>
      <ul>
        <li><b>故障域严格隔离</b>：每条公链作为独立 Spring Boot 热钱包实例运行，可按业务需求选择性部署；单链 RPC 节点波动绝不波及其他公链清结算。</li>
        <li><b>动态代币上架</b>：通过运营中台在线配置各链原生主币及 ERC-20 / BEP-20 / TRC-20 / SPL / Move / Jetton 合约地址、精度与确认块数，实时生效无需重启。</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🌊 金融级账务一致性与幂等防双花</h3>
      <ul>
        <li><b>可审计复式分户账</b>：每笔充值入账与资金归集均受数据库 <code>SELECT ... FOR UPDATE</code> 行锁保护，同步记录不可篡改的 <code>account_transaction</code> 账变流水。</li>
        <li><b>乐观锁提现状态机</b>：出金广播前通过独立事务 CAS 原子锁定订单状态，配合复合唯一索引彻底杜绝重复入账与重复出金。</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔌 跨语言标准化接入与高可靠通知投递</h3>
      <ul>
        <li><b>4 个接口打通充提</b>：内置 <code>HMAC-SHA256</code> + 时间窗 + 随机 Nonce 防重放 HTTP Webhook，无缝适配 Go / Node.js / Python / PHP / Java 业务后端。</li>
        <li><b>指数退避重试与人工重推</b>：上游网关短暂不可用时自动按阶梯周期持久化重试，亦支持通过运营中台一键重置补推。</li>
      </ul>
    </td>
  </tr>
</table>

---

## 可配置三模式多签与门限托管

冷钱包支持通过全局配置（`cold.multisig.mode`）或按单条公链独立覆盖（`cold.multisig.chain-modes.<CHAIN>`）切换或异构组合以下签名托管模式：

| 模式配置值 | 密码学与风控机制 | 链上额外 Gas | 适用业务场景 |
| --- | --- | :---: | --- |
| **`SINGLE`** *(默认)* | 基于冷钱包 Keystore V3 的 1-of-1 自动化 HD 离线签名 | 无 | 高频小额热钱包自动化出金 |
| **`POLICY_QUORUM`** | **离线策略仲裁多签**：Shamir `M-of-N` 分片协同解锁 + 全 18 链风控审批员离线 `Ed25519` 数字签名仲裁与一次性核销放行 | **无** | 18 条异构公链统一多级风控审批与大额出金管控 |
| **`ONCHAIN_MULTISIG`** | **链上原生 / 智能合约多签**：EVM Safe EIP-712 `execTransaction`、TRON 原生账户权限多签、BTC/LTC/DOGE BIP-67 `P2SH`、Sui `0x03` MultiSig、Aptos `0x01` `MultiEd25519`、XRPL `SMT` | 依公链协议 | 链上公开透明、可独立审计的机构财库与多方共管账户 |
| **`TSS_MPC`** | **`(t, n)` MPC 门限密码学签名**：Threshold `secp256k1` ECDSA + Threshold `Ed25519` FROST 局部偏签名聚合，分片独立 `AES-256-GCM` 加密存储，**内存中全程不重构完整私钥** | **无** | 机构级零单点密钥暴露的高安全全链资产托管 |

**配置示例（`wallet-cold` `application.properties` 或启动参数）：**
```properties
# 全局默认启用 2-of-3 离线策略仲裁多签
cold.multisig.mode=POLICY_QUORUM
cold.multisig.threshold=2
cold.multisig.total-signers=3

# 可选：按公链单独指定差异化多签策略（同一冷钱包实例内同时生效）
cold.multisig.chain-modes.ETH=TSS_MPC
cold.multisig.chain-modes.SOL=TSS_MPC
cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
```

---

## 运营与审计中台界面预览

配套提供基于细粒度 RBAC 权限控制的可视化运营与财务审计中台（**[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** + **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)**）：

<table>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>1. 18 链托管架构总览与 9 大审计模块导航</b></p>
      <img src="./docs/assets/console-overview.svg" alt="运营控制台首页总览" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>2. 18 链原生主币与代币合约在线配置</b></p>
      <img src="./docs/assets/console-coins.svg" alt="18链币种与代币合约治理" width="100%" />
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>3. 链上充值清结算与提现状态机监控</b></p>
      <img src="./docs/assets/console-deposits-withdrawals.svg" alt="充值入账与提现状态机" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>4. 自动资金归集、Gas 补给台账与 Webhook 补推</b></p>
      <img src="./docs/assets/console-sweeping-webhooks.svg" alt="自动归集与Webhook回调审计" width="100%" />
    </td>
  </tr>
</table>

---

## 全栈生态仓库

| 仓库名称 | 系统定位 | 核心技术栈 |
| --- | --- | --- |
| **[wallet-central](https://github.com/dhlyf666666/wallet-central)** *(当前仓库)* | **核心托管与清结算引擎**：内网冷钱包 `wallet-cold` + 18 条公链热钱包模块 + Hook SPI 网关 | Java 21 · Spring Boot 3.3 · MyBatis-Plus · Kafka · Redisson · Web3j · Trident · BouncyCastle |
| **[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** | **运营管理与财务审计后端**：9 大账务审计接口、动态合约治理、多签策略管控与细粒度 RBAC | Java 17 (兼容 8) · Spring Boot 2.5 · Spring Security · MyBatis · Druid · Redis |
| **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)** | **可视化运营控制台前端**：多链资产对账、充提状态监控与财务 Excel 报表导出工作台 | Vue 2.6 · Element UI 2.15 · Vuex · Axios |

---

## 18 条主流公链支持矩阵

| 公链生态 | 公链代号 | 热钱包模块 | 默认端口 | 离线签名算法 | 地址格式 | 支持资产标准 |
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

## 系统拓扑与安全边界

```mermaid
flowchart TB
    subgraph Upstream["上游业务层 (交易所 / 支付网关 / Web3 应用)"]
        BIZ["订单中心与核心账务系统"]
    end

    subgraph HotCluster["热钱包业务区 Subnet A (零私钥存储 · 负责区块扫描、清结算调度与交易广播)"]
        HOOK["业务钩子网关 (Webhook / Java SPI)"]
        CORE["核心清结算层 (悲观锁分户入账 · 提现状态机 · 自动 Gas 补给与资金归集)"]
        WORKERS["18 条独立公链热钱包实例 (按需独立部署)"]
    end

    subgraph Middleware["状态与事件底座"]
        KAFKA[("Apache Kafka<br/>block_number → tx → deposit")]
        REDIS[("Redis & Redisson<br/>地址池缓存 / 分布式锁")]
        MYSQL[("MySQL 8.0<br/>9 张核心账务表 (零私钥)")]
    end

    subgraph ColdZone["冷钱包安全隔离区 Subnet B (禁公网出站 · 仅放行授权内网白名单)"]
        VAULT["冷钱包 Keystore V3 密钥库 + Shamir 门限协同解锁"]
        SIGNER["18 链离线签名与多签引擎 (SINGLE / POLICY_QUORUM / ONCHAIN_MULTISIG / TSS_MPC)"]
    end

    subgraph AdminConsole["可视化运营与审计中台"]
        ADMIN["wallet-central-admin"]
        VUE["wallet-central-admin-vue"]
    end

    RPC(("各公链区块链 RPC 节点"))

    BIZ <-->|"HMAC-SHA256 签名 Webhook / Spring SPI"| HOOK
    HOOK <--> CORE
    CORE <--> WORKERS
    WORKERS <--> KAFKA
    WORKERS <--> REDIS
    CORE <--> MYSQL
    WORKERS -->|"① 双层 RSA-2048 加密信封 (未签名交易 + 公开出金地址)"| SIGNER
    SIGNER <-->|"② 多签策略校验与瞬态内存签名"| VAULT
    SIGNER -->|"③ 返回已签名原始交易字节流"| WORKERS
    SIGNER -->|"持久化公开地址与 HD 路径"| MYSQL
    WORKERS <-->|"区块拉取 & 原始交易广播"| RPC
    VUE <--> ADMIN
    ADMIN <--> MYSQL
    ADMIN <--> SIGNER
```

---

## 5 分钟本地沙箱验证

无需同步重型区块链全节点或申请第三方 RPC 密钥——`wallet-cold` 内置**本地模拟 EVM JSON-RPC 节点**与**上游财务回调验签沙箱**，支持在开发机快速验证完整充提清结算闭环：

### Step 1：准备基础中间件（JDK 21 · MySQL 8 · Redis · Kafka）

可通过 Docker 快速启动单节点 KRaft 模式 Kafka：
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

### Step 2：初始化数据库 Schema 并编译构建

```bash
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql -h 127.0.0.1 -u root -p manage < manage_init.sql

mvn clean install
```

### Step 3：启动本地冷热闭环并执行自动化回归验证

```bash
./start-closed-loop.sh
./verify-closed-loop.sh
```

---

## 上游业务快速集成

完整接口契约与请求示例请参阅 **[📘 API 接口与业务集成参考手册 (`docs/API.md`)](./docs/API.md)**：

1. **为用户分配专属充值地址**：
   ```bash
   curl -X POST http://127.0.0.1:8099/cold/address/allocate \
     -H "Content-Type: application/json" \
     -d '{"chainType": "TRX"}'
   ```
2. **配置热钱包上下游清结算 Webhook**：
   ```properties
   wallet.hook.enabled=true
   wallet.hook.app-id=my-exchange-prod
   wallet.hook.secret=YOUR_256_BIT_HMAC_SHARED_SECRET
   wallet.hook.base-url=http://internal-biz-gateway:9000
   ```
   热钱包将自动通过 `HMAC-SHA256` 签名报文对接上游 `/hook/deposit/arrive`（充值到账通知）、`/hook/withdraw/pull`（待处理提现单拉取）、`/hook/withdraw/push`（提现上链哈希回推）及 `/hook/withdraw/cancel`（异常提现撤销回调）。**Node.js / Go / Python / Java** 多语言验签参考实现详见 **[docs/HOOK_SPI.md](./docs/HOOK_SPI.md)**。

---

## 技术文档导航

| 文档路径 | 适用读者 | 内容摘要 |
| --- | --- | --- |
| **[📘 docs/API.md](./docs/API.md)** | **业务研发 / 运维工程师** | **API 接口参考手册**：充值地址派生、清结算 Webhook 契约、冷钱包 Keystore V3 解锁/锁定、Shamir 门限分片、三模式多签审批与管理中台接口全集 |
| **[🚀 docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** | **系统架构师 / DevOps** | **部署与运维配置指南**：冷热子网拓扑、通信密钥自动化生成脚本、冷热钱包按需部署步骤、18 链 RPC 参数核对表、Nginx 配置与运维排障 FAQ |
| **[🔌 docs/HOOK_SPI.md](./docs/HOOK_SPI.md)** | **业务后端研发** | **业务回调与 SPI 规范**：`HookEnvelope` 签名协议详解，附 **Node.js / Go / Python / Java** 四语言标准验签代码 |
| **[🏗️ docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)** | **技术负责人 / 财务审计** | **系统架构与数据模型**：模块分层、零私钥安全边界、充提归集时序图及 MySQL 9 张核心账务表数据字典 |
| **[🛡️ SECURITY.md](./SECURITY.md)** | **安全工程师** | **生产安全策略**：威胁防御机制、上线前安全加固基线与漏洞私密披露流程 |

---

## 演进路线图 (Roadmap)

- [x] 冷热分离双层 RSA-2048 传输加密 + 冷钱包 Keystore V3 密钥库（数据库与热钱包 100% 零私钥）
- [x] 跨语言 `HMAC-SHA256` 签名 HTTP Webhook 与 Java SPI 清结算集成网关
- [x] 18 条主流公链 HD 地址派生、离线冷签、扫块入账、乐观锁提现广播与自动 Gas 补给归集
- [x] 前后端分离 RBAC 可视化运营与财务审计中台（9 大核心模块）
- [x] 可配置三模式多签与门限托管引擎（`POLICY_QUORUM` + Shamir 分片、`ONCHAIN_MULTISIG` 链上原生多签、`(t,n)` `TSS_MPC` 门限签名）
- [ ] `docker-compose` 一键全栈容器化编排（MySQL + Redis + Kafka + Cold/Hot + Console）
- [ ] Prometheus + Grafana 实时可观测性与告警大盘（扫块延迟、热钱包备付金水位告警、归集指标）
- [ ] 基于 EIP-7702 / `CREATE2` 预计算账户的免 Gas 垫付原子归集

---

## 赞助与支持

如果 Wallet Central 为你的团队节省了多链托管底层研发周期，或正在支撑你的生产业务稳定运行，欢迎通过波场网络赞助支持本项目的持续演进与多链维护：

- **支持网络**：`TRON 波场网络 (TRC-20 / TRX)`（仅接收 TRON 网络资产，如 `USDT-TRC20` / `TRX`）
- **赞助地址**：

```text
TAyjKbXhFkoiX3LfXjXXyiYJvs6tsq9uzu
```

<div align="center">
  <img src="./docs/assets/sponsor-tron.png" alt="TRON 赞助收款二维码" width="260" />
</div>

---

## 开源协议与安全声明

本项目基于 **[MIT License](./LICENSE)** 开源。数字资产托管直接关系核心资金安全，在部署至生产环境管理真实资产前，请务必详读 **[docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** 与 **[SECURITY.md](./SECURITY.md)**，关闭沙箱测试开关（`COLD_SANDBOX_ENABLED=false`）、轮换全套非对称与签名密钥、严格执行冷钱包内网隔离并开展独立安全审计。

---

<div align="center">
  <b>如果 Wallet Central 对你的交易所、支付网关或 Web3 业务有所帮助，欢迎点亮右上角 ⭐ Star 支持项目持续演进！</b>
</div>
