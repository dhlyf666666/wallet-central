<div align="center">

**[🌐 English](./README.md)** &nbsp;|&nbsp; **🇨🇳 简体中文**

<br/>

<img src="./docs/assets/hero-banner.svg" alt="Wallet Central Banner" width="100%" />

<br/>

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.2-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Mainnets](https://img.shields.io/badge/Mainnets-18%20Chains-0EA5E9?style=for-the-badge)](#18-条主流公链支持清单)
[![Multi-Sig & MPC](https://img.shields.io/badge/Custody-Keystore%20V3%20%2B%203--Mode%20MultiSig-10B981?style=for-the-badge)](#三种多签方式一行配置自由切换)
[![Kafka](https://img.shields.io/badge/Kafka-Event%20Pipeline-231F20?style=for-the-badge&logo=apachekafka&logoColor=white)](https://kafka.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-F59E0B?style=for-the-badge)](./LICENSE)

<p align="center">
  <b>开箱即用的开源多链冷热钱包系统：覆盖 18 条主流公链充币入账、提币打款、自动垫付 Gas 归集与三种多签风控，100% 私有化部署。</b>
</p>

<p align="center">
  <a href="./docs/API.md"><b>📘 接口对接全手册</b></a> ·
  <a href="./docs/DEPLOYMENT.md"><b>🚀 保姆级部署手册</b></a> ·
  <a href="#1-分钟看懂这套系统怎么跑">工作原理</a> ·
  <a href="#三种多签方式一行配置自由切换">三种多签</a> ·
  <a href="#管理控制台功能界面预览">后台界面</a> ·
  <a href="#5-分钟本地体验无需区块链节点">5 分钟体验</a> ·
  <a href="#赞助与支持">赞助支持</a>
</p>

</div>

---

## 为什么选择 Wallet Central？

做交易所、Web3 支付收银台、链游或商城充提币时，团队通常会卡在两个极端：
- **买商业托管 SaaS（Fireblocks / Cobo 等）**：每个月几千美金起步还要按流水抽成，账本和风控都在别人手里；
- **自己写脚本连节点**：明文私钥直接扔在公网服务器配置文件里、区块高峰期漏扫丢单、用户充值地址收了 USDT 却没 ETH/TRX 付手续费导致归集不出来、每接一条新公链（Solana / Sui / 波场 / TON）都要重头踩一遍坑。

**Wallet Central 把整套成熟的“冷热分离 + 多链充提归集 + 运营对账后台”全部开源给你：**

| 你最关心的问题 | 自己写简易脚本 | 商业托管 SaaS | **Wallet Central (本项目)** |
| --- | :---: | :---: | :---: |
| **数据库被黑了会丢币吗？** | 明文私钥在库里，被拖库即归零 | 第三方托管 | **数据库与热钱包 100% 零私钥（连加密私钥都不存），密钥只锁在内网冷钱包保险箱** |
| **支持多签审批吗？** | 基本不支持 | 收费高级功能 | **同时内置 3 种多签（多人签字放行 / 链上原生多签 / MPC 门限签名），改配置即可切换** |
| **支持哪些公链？** | 通常只有 1~2 条 EVM 链 | 按链加钱 | **内置 18 条主流公链（ETH/BSC/波场/BTC/Solana/Sui/Aptos/TON/XRP/L2 等），用哪条起哪条** |
| **USDT 地址没路费怎么归集？** | 人工一个个地址打 Gas | 自动（收费） | **全自动归集：发现代币地址缺路费，热钱包自动先打精准 Gas，到账后自动汇总归集** |
| **对接现有业务难吗？** | 强耦合难维护 | 绑死厂商 SDK | **跟语言无关！只要接 4 个简单的 HTTP JSON 接口（分配地址 + 充值通知 + 提现拉单/回传）** |
| **本地测试麻烦吗？** | 要搭几百 GB 节点 | 要申请各种 Key | **自带本地模拟链和模拟业务桩，笔记本上 5 分钟零外部节点跑通充提全流程** |

---

## 1 分钟看懂这套系统怎么跑

不用看复杂的密码学公式，日常业务跑起来其实只有 **4 步**：

1. **给用户发充值地址**：用户点“充值”时，你的业务系统调一下冷钱包 `POST /cold/address/allocate`，拿到一个全新的收款地址展示给用户（数据库里只记这个公开地址和编号，不存任何私钥）。
2. **用户充币自动通知你**：各条链的热钱包 24 小时盯着区块链，发现有人往你的地址转了币且确认数达标后，自动入账并发 HTTP 通知（带防伪签名）告诉你的业务系统“给某某地址加多少钱”。
3. **零散资金自动汇总归集**：散落在几千个用户充值地址里的币达到设定门槛（比如满 `10 USDT`）后，系统自动判断够不够手续费——不够就先从热钱包打一点点路费过去，然后自动把钱全部归集到你的冷钱包归集地址。
4. **用户提币自动冷签打款**：热钱包定时从你的业务系统拉取“已审核通过”的提现单，把**未签名交易**发给内网冷钱包盖章（若开启了多签，则等够人签字后盖章），拿到签名后广播上链，并把链上 `txHash` 回传给你。

---

## 四大核心能力

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🔐 数据库与热钱包“零私钥” + Keystore V3 保险箱</h3>
      <ul>
        <li><b>拖库也不丢私钥</b>：MySQL <code>address</code> 表和全部 18 个连公网的热钱包里<b>没有任何私钥</b>，彻底切断公网机器失陷导致资产被盗的路径。</li>
        <li><b>一套主种子管 18 条链</b>：内网冷钱包用 <code>PBKDF2-HMAC-SHA512</code>（21 万次加密）+ <code>AES-256-GCM</code> 锁住主种子，签交易时只在内存算一下立即清零，还支持拆成多份密码交给多位合伙人联合开锁。</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>⚡ 18 条公链按需启动，互不拖累</h3>
      <ul>
        <li><b>用哪条链就起哪条链</b>：每条公链都是独立的 Spring Boot 程序——你只做波场和以太坊就只起 <code>wallet-tron</code> 和 <code>wallet-eth</code>，某条链节点卡顿绝不影响其他链充提。</li>
        <li><b>新增 EVM 链只需 10 行配置</b>：基于公共模块 <code>wallet-evm-core</code>，接入任何兼容以太坊的新链几乎零代码。</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🌊 不漏单、不双花的金融级账本</h3>
      <ul>
        <li><b>Kafka 排队抗高峰 + 行锁账本</b>：扫区块、筛交易、入账分三步队列削峰；入账带数据库行锁，提现带乐观锁防并发重复打款。</li>
        <li><b>后台随时加新代币</b>：想新支持一个 ERC-20 / TRC-20 / SPL 代币？直接在管理后台页面填上合约地址和精度，立刻生效，不用重启服务。</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔌 任何语言后端 30 分钟就能接完</h3>
      <ul>
        <li><b>标准 HTTP Webhook</b>：不管是 Go、Node.js、Python、PHP 还是 Java，接 4 个简单的 JSON 接口就能打通充提（文档附带各语言现成验签代码）。</li>
        <li><b>通知失败自动重试</b>：你的业务系统升级重启也没关系，钱包会自动重试推送，还可以在后台页面一键手工补推。</li>
      </ul>
    </td>
  </tr>
</table>

---

## 三种多签方式（一行配置自由切换）

你可以在冷钱包配置里全局选一种模式，**甚至可以给不同公链同时配不同的模式**（比如波场用链上原生多签、以太坊用 MPC、其他链用多人审批放行）：

| 配置值 (`cold.multisig.mode`) | 大白话解释它是怎么工作的 | 链上多花手续费吗？ | 最适合什么场景？ |
| --- | --- | :---: | --- |
| **`SINGLE`** *(默认)* | **全自动单签**：热钱包发来待签交易，冷钱包核验身份无误后直接签名，秒级自动出款。 | 不多花 | 日常小额自动化热钱包快速提现 |
| **`POLICY_QUORUM`** | **银行金库双人刷卡模式**：冷钱包先把提现拦下生成待批单，必须比如 **3 个风控官里至少 2 人**用各自的密钥签字同意，冷钱包才给交易盖章放行（18 条链全通用）。 | **不多花** | 希望一套审批流程管住全部 18 条链的大额出金 |
| **`ONCHAIN_MULTISIG`** | **区块链公开联名账户**：直接走公链官方多签（以太坊 **Safe 多签合约**、**波场原生账户权限多签**、**比特币 `3...` 多签地址**、**Sui / Aptos / XRP 原生多签**），链上浏览器公开可查。 | 按各公链规则 | 公司财库金库、需要链上公开透明审计的资金池 |
| **`TSS_MPC`** | **MPC 掰钥匙门限签名**：把密钥拆成 3 份各自独立加密保存；签交易时任意 2 份各算一半偏签名直接拼成标准签名，**全程连内存里都不会拼出完整私钥**。 | **不多花** | 机构级高安全托管，既不要单点私钥，又不想多交链上 Gas |

**配置示例（写在 `wallet-cold` 的 `application.properties` 或启动参数里）：**
```properties
# 全局默认需要 3 人中至少 2 人同意 (2-of-3)
cold.multisig.mode=POLICY_QUORUM
cold.multisig.threshold=2
cold.multisig.total-signers=3

# 可选：给特定公链单独指定其他多签方案（同一台冷钱包同时生效！）
cold.multisig.chain-modes.ETH=TSS_MPC
cold.multisig.chain-modes.SOL=TSS_MPC
cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
```

---

## 管理控制台功能界面预览

配套提供完整的后台管理系统（**[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** + **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)**），查余额、配新币合约、看充提进度、导出财务对账 Excel 一目了然：

<table>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>1. 18 链托管总览与 9 大财务模块导航</b></p>
      <img src="./docs/assets/console-overview.svg" alt="管理控制台首页总览" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>2. 18 链主链币与代币合约在线配置（免重启）</b></p>
      <img src="./docs/assets/console-coins.svg" alt="18链币种与代币合约治理" width="100%" />
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <p align="center"><b>3. 链上充值实时入账与提现状态追踪</b></p>
      <img src="./docs/assets/console-deposits-withdrawals.svg" alt="充值入账与提现状态机" width="100%" />
    </td>
    <td width="50%" valign="top">
      <p align="center"><b>4. 自动归集、垫付 Gas 台账与失败通知一键重推</b></p>
      <img src="./docs/assets/console-sweeping-webhooks.svg" alt="自动归集与Webhook回调审计" width="100%" />
    </td>
  </tr>
</table>

---

## 三个配套代码仓库说明

| 仓库 | 它是干嘛的？ | 技术栈 |
| --- | --- | --- |
| **[wallet-central](https://github.com/dhlyf666666/wallet-central)** *(当前仓库)* | **核心钱包引擎**：包含内网冷钱包 `wallet-cold` + 18 条公链热钱包程序 + 业务回调模块 | Java 21 · Spring Boot 3.3 · MyBatis-Plus · Kafka · Redis · Web3j · Trident · BouncyCastle |
| **[wallet-central-admin](https://github.com/dhlyf666666/wallet-central-admin)** | **管理后台后端**：提供网页后台所需的查账、配币种、提现干预、多签治理与权限管理接口 | Java 17 (兼容 8) · Spring Boot 2.5 · Spring Security · MyBatis · Druid · Redis |
| **[wallet-central-admin-vue](https://github.com/dhlyf666666/wallet-central-admin-vue)** | **管理后台前端网页**：运营和财务人员登录使用的可视化控制台 | Vue 2.6 · Element UI 2.15 · Vuex · Axios |

---

## 18 条主流公链支持清单

| 公链名称 | 公链代号 | 对应模块 | 默认端口 | 地址格式 | 支持币种与代币类型 |
| --- | :---: | --- | :---: | --- | --- |
| **Ethereum (以太坊)** | `ETH` | `wallet-eth` | `8091` | `0x...` | `ETH` + 所有 ERC-20 代币 (如 USDT/USDC) |
| **BNB Chain (币安链)** | `BNB` | `wallet-bsc` | `8092` | `0x...` | `BNB` + 所有 BEP-20 代币 |
| **TRON (波场)** | `TRX` | `wallet-tron` | `8093` | `T...` | `TRX` + 所有 TRC-20 代币 (如 USDT-TRC20) |
| **Bitcoin (比特币)** | `BTC` | `wallet-btc` | `8094` | `1...` / 多签 `3...` | 原生 `BTC` |
| **Solana** | `SOL` | `wallet-sol` | `8106` | Base58 地址 | `SOL` + 所有 SPL Token 代币 |
| **Sui Network** | `SUI` | `wallet-sui` | `8107` | `0x...` (64位) | `SUI` + Move 代币 |
| **Aptos** | `APT` | `wallet-apt` | `8108` | `0x...` (64位) | `APT` + Move 代币 |
| **TON** | `TON` | `wallet-ton` | `8109` | `UQ...` | `TON` + Jettons 代币 |
| **XRP Ledger (瑞波)** | `XRP` | `wallet-xrp` | `8110` | `r...` | `XRP` + Issued 代币 |
| **Polygon** | `POLYGON` | `wallet-polygon` | `8101` | `0x...` | `POL` + Polygon ERC-20 |
| **Arbitrum One** | `ARB` | `wallet-arb` | `8102` | `0x...` | `ETH` + Arbitrum ERC-20 |
| **Optimism** | `OP` | `wallet-op` | `8103` | `0x...` | `ETH` + OP ERC-20 |
| **Base** | `BASE` | `wallet-base` | `8104` | `0x...` | `ETH` + Base ERC-20 |
| **Avalanche C-Chain** | `AVAX` | `wallet-avax` | `8105` | `0x...` | `AVAX` + ARC-20 |
| **Litecoin (莱特币)** | `LTC` | `wallet-ltc` | `8111` | `L...` / 多签 `M...` | 原生 `LTC` |
| **Dogecoin (狗狗币)** | `DOGE` | `wallet-doge` | `8112` | `D...` | 原生 `DOGE` |
| **Filecoin** | `FIL` | `wallet-fil` | `8095` | `f1...` | 原生 `FIL` |
| **Aleo** | `ALEO` | `wallet-aleo` | `8096` | `aleo1...` | 原生 `ALEO` |

---

## 系统整体分工图

```mermaid
flowchart TB
    subgraph Upstream["你的业务系统 (交易所 / 商城收银台 / Web3 应用)"]
        BIZ["用户订单与账户服务"]
    end

    subgraph HotCluster["公网热钱包区 (无任何私钥 · 只负责扫链与广播交易)"]
        HOOK["业务回调模块 (Webhook / Java SPI)"]
        CORE["清结算总管家 (入账加钱 · 提现调度 · 自动打Gas归集)"]
        WORKERS["按需启动的 18 条公链热钱包程序"]
    end

    subgraph Middleware["基础中间件"]
        KAFKA[("Kafka 消息队列")]
        REDIS[("Redis 缓存与锁")]
        MYSQL[("MySQL 账务库 (零私钥)")]
    end

    subgraph ColdZone["内网冷钱包隔离区 (禁连外网 · 只接热钱包内网请求)"]
        VAULT["Keystore V3 加密保险箱 + Shamir 多人分片开锁"]
        SIGNER["18 链离线签名中心 (支持单签 / 审批多签 / 链上多签 / MPC)"]
    end

    subgraph AdminConsole["可视化运营后台"]
        ADMIN["wallet-central-admin"]
        VUE["wallet-central-admin-vue"]
    end

    RPC(("各公链区块链节点"))

    BIZ <-->|"充值到账通知 / 提现拉单与回传哈希"| HOOK
    HOOK <--> CORE
    CORE <--> WORKERS
    WORKERS <--> KAFKA
    WORKERS <--> REDIS
    CORE <--> MYSQL
    WORKERS -->|"① 发送未签名交易 + 公开地址 (双层 RSA 加密)"| SIGNER
    SIGNER <-->|"② 保险箱校验权限并签名"| VAULT
    SIGNER -->|"③ 只返回签好名的交易串"| WORKERS
    SIGNER -->|"只把公开地址存入数据库"| MYSQL
    WORKERS <-->|"扫块 & 广播上链"| RPC
    VUE <--> ADMIN
    ADMIN <--> MYSQL
    ADMIN <--> SIGNER
```

---

## 5 分钟本地体验（无需区块链节点）

想先在自己电脑上看一眼完整效果？不用搭区块链节点，也不用去申请任何第三方 RPC Key——项目自带了**本地模拟链**和**一键体验脚本**：

### 第 1 步：确保本地有 MySQL 8、Redis 和 Kafka（附 Docker 一键启动 Kafka）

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

### 第 2 步：导入数据库表并编译

```bash
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql -h 127.0.0.1 -u root -p manage < manage_init.sql

mvn clean install
```

### 第 3 步：一键启动并跑通“分配地址 ➔ 充币到账回调 ➔ 提现冷签打款”全流程

```bash
./start-closed-loop.sh
./verify-closed-loop.sh
```

---

## 怎么对接到你的业务系统？

详细请求参数和返回示例请直接查看 **[📘 接口与业务对接全手册 (`docs/API.md`)](./docs/API.md)**，核心只需要两步：

1. **给用户生成充值地址时**，调冷钱包接口：
   ```bash
   curl -X POST http://127.0.0.1:8099/cold/address/allocate \
     -H "Content-Type: application/json" \
     -d '{"chainType": "TRX"}'
   ```
2. **在热钱包配好你的业务系统地址**，接收充值通知和提供提现拉单：
   ```properties
   wallet.hook.enabled=true
   wallet.hook.app-id=my-app
   wallet.hook.secret=换成你自己的签名密钥
   wallet.hook.base-url=http://你的业务服务内网IP:9000
   ```
   钱包会自动调用你的 `/hook/deposit/arrive`（充币到账）、`/hook/withdraw/pull`（拉待打款提现单）、`/hook/withdraw/push`（回传提现链上哈希）。Node.js / Go / Python / Java 现成验签代码见 **[docs/HOOK_SPI.md](./docs/HOOK_SPI.md)**。

---

## 完整文档导航（强烈推荐按顺序阅读）

| 文档 | 适合谁看？ | 里面讲了什么？ |
| --- | --- | --- |
| **[📘 docs/API.md](./docs/API.md)** | **业务后端研发 / 运维** | **全量接口手册**：分配充值地址、充提回调字段、冷钱包保险箱开锁/锁死、Shamir 多人分片开锁、三种多签审批接口与后台 API 全示例 |
| **[🚀 docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** | **运维 / 架构师** | **手把手部署手册**：Docker 环境准备、一键生成全套通信密钥脚本、冷热钱包分步启动、18 链参数表、Nginx 后台配置与常见排错 FAQ |
| **[🔌 docs/HOOK_SPI.md](./docs/HOOK_SPI.md)** | **业务后端研发** | **业务回调验签指南**：Webhook 报文规范，附 **Node.js / Go / Python / Java** 四种语言可直接复制的验签代码 |
| **[🏗️ docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)** | **技术负责人 / 财务对账** | **架构与数据表字典**：冷热隔离安全原理、充提归集流程图以及 MySQL 9 张核心账务表每个字段的含义 |
| **[🛡️ SECURITY.md](./SECURITY.md)** | **安全负责人** | **生产安全基线**：上真钱前的安全检查清单与漏洞私密上报方式 |

---

## 演进路线图 (Roadmap)

- [x] 冷热分离双层 RSA-2048 通信加密 + Keystore V3 保险箱（数据库与热钱包 100% 零私钥）
- [x] 跨语言 `HMAC-SHA256` 签名 Webhook 与 Java SPI 业务对接钩子
- [x] 18 条主流公链地址派生、离线签名、扫块入账、提现广播与自动打 Gas 归集
- [x] 前后端分离可视化运营与财务对账后台（9 大核心模块）
- [x] 可插拔三种多签与门限托管（`POLICY_QUORUM` + Shamir 分片、`ONCHAIN_MULTISIG` 链上原生多签、`TSS_MPC` 门限签名）
- [ ] `docker-compose` 一键全栈容器化编排（MySQL + Redis + Kafka + Cold/Hot + Console）
- [ ] Prometheus + Grafana 监控告警大盘（扫块延迟、热钱包余额不足告警、归集统计）
- [ ] 基于 EIP-7702 / `CREATE2` 预计算地址的免打路费原子归集

---

## 赞助与支持

如果 Wallet Central 帮你的团队省下了几个月的多链钱包研发成本，或正在支撑你的业务稳定运行，欢迎通过波场网络赞助支持项目的持续维护：

- **支持网络**：`TRON 波场网络 (TRC-20 / TRX)`（仅支持 TRON 网络资产收款，如 `USDT-TRC20` / `TRX`）
- **赞助地址**：

```text
TAyjKbXhFkoiX3LfXjXXyiYJvs6tsq9uzu
```

<div align="center">
  <img src="./docs/assets/sponsor-tron.png" alt="TRON 赞助收款二维码" width="260" />
</div>

---

## 开源协议与安全声明

本项目基于 **[MIT License](./LICENSE)** 免费开源。数字资产托管涉及资金安全，在正式上线管理真实资产前，请务必阅读 **[ docs/DEPLOYMENT.md ](./docs/DEPLOYMENT.md)** 与 **[ SECURITY.md ](./SECURITY.md)**，关闭测试沙箱开关（`COLD_SANDBOX_ENABLED=false`）、更换全部密钥并做好冷钱包内网隔离。

---

<div align="center">
  <b>如果这个项目对你有帮助，欢迎点亮右上角 ⭐ Star 支持！</b>
</div>
