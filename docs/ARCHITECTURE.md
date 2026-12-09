# 系统架构与核心数据模型

本文档阐述 **Wallet Central** 的模块分层结构、冷热钱包密码学安全边界、三模式多签与门限托管机制、核心清结算时序以及数据库表结构规范。

---

## 1. 模块分层架构

| 架构层级 | 模块名称 | 核心职责说明 |
| --- | --- | --- |
| **冷钱包安全隔离层** | `wallet-cold` | 独立运行于内网安全隔离区的密钥管理与离线签名中心。封装 Keystore V3 加密密钥库、18 链 `BIP-32/BIP-44/SLIP-0010` HD 地址派生、离线交易签名及三模式多签/门限密码学引擎。 |
| **公链热钱包执行层** | `wallet-{eth,bsc,polygon,arb,op,base,avax,sol,sui,apt,ton,tron,xrp,btc,ltc,doge,fil,aleo}` | 单链单进程独立部署的 Spring Boot 热钱包实例（**零私钥存储**）。负责对应公链的区块扫描、回执解析、余额查询、Gas 估算与已签名原始交易广播。 |
| **通用 EVM 抽象层** | `wallet-evm-core` | 抽象 EIP-155 兼容公链的标准扫块、ERC-20 `Transfer` 事件核验与冷签交互流程，支持通过纯配置快速扩展任意 EVM L1/L2 网络。 |
| **核心清结算与钩子层** | `wallet-service` | 实现跨链统一的悲观锁分户入账（`DepositTopicConsumerImpl`）、乐观锁提现状态机（`WithdrawServiceImpl`）、自动 Gas 补给与归集（`CollectServiceImpl`）、指数退避通知投递及 Hook SPI。 |
| **领域模型与持久层** | `wallet-model` / `wallet-dao` / `wallet-support` | 提供 9 张核心账务表的 MyBatis-Plus 持久层映射、Redis/Redisson 分布式锁、动态 Kafka 消费容器以及双层 RSA-2048 传输信封协议（`CoolWalletFormatParam`）。 |

---

## 2. 冷热钱包密码学安全边界

1. **数据库与热钱包节点 100% 零私钥架构**
   - 共享业务数据库 `manage.address` 仅持久化公开地址 `address`、HD 派生路径 `hd_path`（如 `m/44'/60'/0'/0/5`）与公钥指纹 `key_fingerprint`，**不存储任何明文或密文私钥**。
   - 全部 18 个面向公网 RPC 的热钱包节点仅持有公开出金地址配置；跨网签名请求仅传输未签名交易参数与公开 `fromAddress`，从根源上消除数据库泄露或公网主机失陷导致的私钥失窃风险。
2. **冷钱包 Encrypted Keystore V3 与瞬态内存派生**
   - 冷钱包使用操作员高熵口令经 **`PBKDF2-HMAC-SHA512`（210,000 次迭代 + 256-bit 随机盐）** 派生密钥加密密钥（KEK），以 **`AES-256-GCM`（96-bit 随机 IV + 128-bit 认证标签 + AAD 绑定）** 将 512-bit 主种子密封于 POSIX `0600` 权限的 `keystore.v3.json` 中。
   - 离线签名时，冷钱包在受控内存内按 `(chain, fromAddress)` 瞬态派生对应子私钥完成签名，并在 `finally` 块中立即调用 `Arrays.fill(keyBytes, (byte) 0)` 擦除内存字节。
3. **三模式可插拔多签与门限托管机制（全局或按公链异构配置）**
   - **`POLICY_QUORUM`（离线策略仲裁多签 + Shamir 门限分片）**：支持将冷钱包主口令按有限域 $\text{GF}(2^8)$ 拆分为 `M-of-N` 保管人分片协同解锁；出金交易签名前强制校验 `M-of-N` 名风控审批员的离线 `Ed25519` 数字签名并执行一次性核销防重放，链上零额外 Gas 成本。
   - **`ONCHAIN_MULTISIG`（链上原生 / 智能合约多签）**：从隔离共签 HD 分支（`account = 2`）生成原生链上多签报文，涵盖 EVM Safe EIP-712 `execTransaction`、TRON 原生账户权限多签、BTC/LTC/DOGE BIP-67 `P2SH OP_CHECKMULTISIG`、Sui `0x03` MultiSig、Aptos `0x01` `MultiEd25519` 及 XRPL `SMT` 多签。
   - **`TSS_MPC`（$(t, n)$ 无私钥重构门限签名）**：各密钥分片使用独立派生 KEK 以 `AES-256-GCM` 单独加密存储于 `mpc-shard-{i}.v3.json`（`0600`）；基于两轮 Threshold `secp256k1` ECDSA 与两轮 Threshold `Ed25519` FROST 局部偏签名聚合产出标准链上签名，内存中全程不重构完整私钥。

---

## 3. 核心清结算时序

### 3.1 区块扫描、分户入账与到账 Webhook 投递

热钱包通过 **`block_number → tx → deposit`** 三级 Kafka 异步流水线解耦区块拉取、交易过滤与账务落库，应对高并发出块峰值：

```mermaid
sequenceDiagram
    participant Node as 区块链 RPC 节点
    participant Hot as 热钱包扫块与消费服务
    participant Kafka as Apache Kafka 流水线
    participant DB as MySQL 账务数据库
    participant Biz as 上游业务系统

    Hot->>Node: 1. 查询最新安全确认区块高度 (latest - confirmBlocks)
    Hot->>Kafka: 2. 投递待解析区块号至 {chain}_block_number
    Kafka-->>Hot: 3. 拉取区块交易列表，投递候选哈希至 {chain}_tx
    Kafka-->>Hot: 4. 校验链上回执状态并通过 Redis 匹配托管充值地址与合约
    Hot->>Kafka: 5. 命中托管地址，投递标准化入账报文至 {chain}_deposit
    Kafka-->>DB: 6. 单事务原子执行：写入 deposit + FOR UPDATE 行锁累加 account + 记录 account_transaction + 生成 notify
    Hot->>Biz: 7. 异步投递 HMAC-SHA256 签名充值回调 (/hook/deposit/arrive)
    Biz-->>Hot: 8. 返回确认响应 {"code": 0}，更新 notify.status = 1
```

### 3.2 提现增量拉取、离线冷签与链上广播

```mermaid
sequenceDiagram
    participant Biz as 上游业务系统
    participant Hot as 热钱包提现调度服务
    participant DB as MySQL (withdraw)
    participant Cold as 冷钱包服务 (8099)
    participant Node as 区块链 RPC 节点

    Hot->>Biz: 1. 按最大 biz_id 游标增量拉取待出金订单 (/hook/withdraw/pull)
    Biz-->>Hot: 2. 返回已审核提现单列表
    Hot->>DB: 3. 幂等校验并持久化 withdraw (status = 0 SAVED)
    Hot->>DB: 4. 独立事务乐观锁 CAS 抢占状态为 1 (PENDING)，防止并发重复出金
    Hot->>Cold: 5. 双层 RSA-2048 信封发送“未签名交易 + 公开出金地址”（零私钥传输）
    Note over Cold: 若启用 POLICY_QUORUM 且未达 M-of-N 审批阈值，<br/>返回 202 挂起并保持 SAVED 待审；<br/>仲裁通过（或 SINGLE / ONCHAIN_MULTISIG / TSS_MPC）后执行离线签名
    Cold-->>Hot: 6. 返回已签名原始交易字节流
    Hot->>Node: 7. 广播原始交易上链，获取链上 txHash
    Hot->>DB: 8. 持久化 txHash 并流转状态至 2 (HASHED)
    Hot->>Biz: 9. 回推链上交易哈希 (/hook/withdraw/push)
    Biz-->>Hot: 10. 返回确认响应 {"code": 0}，状态流转至 3 (PUSHED)
```

### 3.3 沉淀资金自动归集与原生 Gas 补给

1. 归集调度器定时扫描 `account` 表，筛选 `balance >= coin.min_collect_amount` 的充值分户并加 `SELECT ... FOR UPDATE` 悲观行锁。
2. **主链原生币归集（`type = main`）**：实时估算链上网络手续费 `fee`，全额扣减分户账面余额并写入 `collect` 类型账变流水，请求冷钱包离线签名后将 `balance - fee` 划转至冷钱包归集地址 `wallet.collectAddress`。
3. **合约代币归集（`type = token`）**：
   - 先核验该充值地址链上原生主币余额是否足以覆盖合约执行 Gas（或波场带宽/能量费用）；
   - 若原生 Gas 不足，自动由当前公链热钱包向该地址发起精准 Gas 补给交易并记录 `fee_transfer` 审计台账；
   - 待下一调度周期 Gas 到账确认后，自动执行合约代币全额归集并同步更新对应充值记录 `is_collect = 1`。

---

## 4. 核心账务数据表字典

| 数据表名 | 领域定位 | 关键字段与约束说明 |
| --- | --- | --- |
| **`coin`** | **多链币种与合约配置表** | `chain_type`（所属公链）、`type`（`main` 原生主币 / `token` 合约代币）、`address`（代币合约地址，主币为 `"0"`）、`coin_decimals`（精度）、`min_collect_amount`（最小归集阈值） |
| **`address`** | **托管充值地址元数据表** | `chain_type`、`address`（公开充值地址）、`hd_path`（冷钱包 HD 派生路径）、`key_fingerprint`（公钥指纹，**全表零私钥存储**） |
| **`account`** | **分户资产余额账本表** | `coin_id`、`coin_name`、`address`、`balance`（未归集分户实时账面余额，更新受 `FOR UPDATE` 行锁保护） |
| **`account_transaction`** | **分户复式账变流水表** | `account_id`、`type`（`deposit` 充值入账 / `collect` 归集出账）、`ref_id`、`amount`、`real_amount`、`fee` |
| **`deposit`** | **链上充值清结算表** | `hash`（链上交易哈希，复合幂等约束）、`from_address`、`to_address`、`amount`、`block_number`、`is_collect`（`0` 未归集 / `1` 已归集） |
| **`withdraw`** | **链上提现状态机表** | `biz_id`（上游业务单号）、`address`、`amount`、`hash`、`status`（`0` 已保存, `1` 上链处理中, `2` 已上链, `3` 已回推, `4` 待撤销, `5` 已撤销, `6` 热钱包余额不足） |
| **`collect`** | **自动资金归集台账表** | `transaction_id`、`collect_from_address`（源充值分户）、`collect_to_address`（冷钱包归集目标地址）、`collect_amount`、`collect_hash` |
| **`fee_transfer`** | **归集 Gas 补给台账表** | `account_id`、`from_address`（热钱包出金地址）、`to_address`（目标充值分户）、`amount`、`txid` |
| **`notify`** | **业务 Webhook 投递审计表** | `url`、`params`（签名信封 JSON）、`status`（`0` 待投递, `1` 投递成功, `2` 退避重试中, `3` 超限挂起）、`error_count` |
