# 系统架构与核心数据流设计

本文档详细阐述 **Wallet Central** 的分层结构、冷热钱包密码学信任边界、核心清结算状态机以及数据库表结构设计。

---

## 1. 模块分层职责

| 层级 | 模块 | 说明 |
| --- | --- | --- |
| **领域与协议层** | `wallet-model` | 定义公链枚举 `Chain`、提现状态机 `WithdrawStatus`、冷热通信参数加解密 `CoolWalletFormatParam` 以及业务钩子协议 `HookEnvelope` / `HookSignUtil`。 |
| **数据持久层** | `wallet-dao` | 基于 MyBatis-Plus 3.5 与 `dynamic-datasource` 封装 9 张核心账务表的 ORM 实体与 Mapper（支持 `SELECT ... FOR UPDATE` 悲观锁账变）。 |
| **中间件支撑层** | `wallet-support` | 封装 Lettuce `RedisTemplate`、`Redisson` 分布式可重入锁与动态编程式 `DynamicKafkaListenerService` 消费容器。 |
| **清结算与钩子层** | `wallet-service` | 实现与公链无关的通用账务流转（`AccountService`）、入账落库（`DepositTopicConsumerImpl`）、持久化通知投递（`NotifyServiceImpl`）、提现调度（`WithdrawServiceImpl`）、自动归集（`CollectServiceImpl`）、`StandardChainWorkerAutoConfig` 自动引导器及业务钩子 SPI。 |
| **通用 EVM 引擎层** | `wallet-evm-core` | 抽象 EIP-155 兼容公链的统一区块扫描、ERC-20 解析、Gas 估算与离线签名流程，驱动 Polygon / Arbitrum / Optimism / Base / Avalanche 等 EVM L1/L2 模块。 |
| **18 链公链适配层** | `wallet-{eth,bsc,polygon,arb,op,base,avax,sol,sui,apt,ton,tron,xrp,btc,ltc,doge,fil,aleo}` | 各公链独立运行的 Spring Boot Worker，实现 `ChainService` 与 `ChainTopicConsumerService`，对接各链 JSON-RPC / REST / gRPC 节点。 |
| **冷钱包隔离层** | `wallet-cold` | 独立运行于受控安全区的签名与密钥托管服务，提供 18 链 `/cold/address/*` 地址派生与 `/sign/*` 离线签名接口。 |

---

## 2. 冷热钱包密码学信任边界（零私钥数据库与 Keystore V3 HD 隔离）

1. **BIP-32 / BIP-44 / SLIP-0010 分层确定性派生与 Keystore V3 密封存储**
   - `wallet-cold` 采用机构级 **Encrypted Keystore V3** 规范（`~/.wallet-central/cold-vault/keystore.v3.json`，POSIX `0600` 权限）：操作员口令经 **`PBKDF2-HMAC-SHA512`（210,000 次迭代 + 256-bit 随机盐）** 派生 256-bit KEK，以 **`AES-256-GCM`（96-bit 随机 IV + 128-bit 认证标签 + AAD 绑定）** 密封 512-bit 主种子（Master Seed），口令与 KEK 永不落盘且用完即清零。
   - 全部 18 条公链按 **SLIP-0044** 独立 CoinType 严格密码学隔离：`secp256k1` 公链遵循 **BIP-32 / BIP-44**（`m/44'/{coinType}'/{account}'/0/{index}`），`Ed25519` 公链遵循 **SLIP-0010** 全硬化派生（`m/44'/{coinType}'/{account}'/{index}'`）；其中 `account = 0` 派生用户充值地址，`account = 1` 派生各链热钱包出金地址。
   - **业务数据库与热钱包节点 100% 零私钥**：MySQL `manage.address` 表仅存储公开地址 `address`、HD 派生路径 `hd_path` 与公钥指纹 `key_fingerprint`（**既无明文私钥，亦无私钥密文**）；全部 18 个热钱包 Worker 配置文件均只配置公开地址 `hotWalletAddress`，彻底杜绝数据库拖库或热钱包宿主机沦陷导致的私钥泄露。
2. **冷热传输层零私钥双向非对称保护（`CoolWalletFormatParam`）**
   - 热钱包发起签名请求时，**仅传输公开 `fromAddress` 与未签名交易参数（严禁跨网传输任何私钥）**：
     1. 自动注入时间戳 `_ts` 与一次性随机 `_nonce`（5 分钟时间窗 + 防重放缓存），附加上共享签名盐计算 `BCrypt` 摘要；
     2. 使用热钱包自身私钥 `REQUEST_PRIVATE_KEY` 执行内层 RSA-2048 签名加密（身份认证，防伪造请求源）；
     3. 使用冷钱包公钥 `COOL_PUBLIC_KEY` 执行外层 RSA-2048 信封加密（机密性保护，仅冷钱包可解）。
   - 冷钱包验签通过后，在受控内存内根据 `(chain, fromAddress)` 瞬态派生 32 字节子私钥完成离线签名，并在 `finally` 块中立即调用 `Arrays.fill(keyBytes, (byte) 0)` 擦除内存私钥，仅向热钱包返回已签名的原始交易字节流。
3. **三模式可插拔多签与门限密码学托管引擎（`cold.multisig.mode` & `cold.multisig.chain-modes.<CHAIN>`）**
   - **`POLICY_QUORUM`（策略仲裁多签 + GF($2^8$) Shamir 分片金库）**：主口令支持按有限域 GF($2^8$) (`0x11B`) 拆分为 `M-of-N` 保管人分片协同解锁（`/cold/vault/shamir/*`）；全 18 链交易签名前由 `PolicyQuorumEngine` 校验 `M-of-N` 风控审批员的离线 `Ed25519` 数字签名并执行一次性核销防重放，未达阈值时返回 `202 MULTISIG_PENDING_QUORUM`，链上零额外 Gas 开销。
   - **`ONCHAIN_MULTISIG`（链上原生 / 智能合约多签）**：由 `OnChainMultisigEngine` 从隔离共签分支（`account = 2`）构造原生链上多签报文：EVM 7 链输出标准 **Safe EIP-712 `SafeTx`** 升序 Owner 紧凑签名与 `execTransaction` 交易；波场输出 **Account Permission 多重签名 Protobuf**；BTC / LTC / DOGE 输出 **BIP-67 字典序公钥 `P2SH OP_CHECKMULTISIG`** 赎回脚本与解锁脚本；Sui 输出 **`0x03` MultiSig**；Aptos 输出 **`0x01` MultiEd25519**；XRPL 输出 **`SMT\0` Signers 多签**。
   - **`TSS_MPC`（$(t, n)$ 无私钥重构门限密码学签名）**：由 `TssMpcEngine` 在椭圆曲线阶 $\mathbb{Z}_q$ 上拆分密钥标量并以独立派生 KEK 加密存储至 `mpc-shard-{i}.v3.json`（`0600`）；`secp256k1` 公链执行两轮盲化随机数 **Threshold ECDSA** 偏签名聚合，`Ed25519` 公链执行两轮 **Threshold Ed25519 FROST**（Edwards25519 素数域点承诺 + 局部偏签名）聚合，全程不在内存中还原完整私钥，且链上产物与标准单签 100% 一致。

---

## 3. 核心业务时序

### 3.1 区块扫描、充值入账与到账钩子回调

```mermaid
sequenceDiagram
    participant Node as 区块链 RPC 节点
    participant Job as 热钱包定时任务 (scanBlock)
    participant Redis as Redis 地址/游标缓存
    participant Kafka as Apache Kafka
    participant Worker as 热钱包消费线程
    participant DB as MySQL (manage)
    participant Hook as 上游业务系统 (DepositArrivalHook)

    Job->>Redis: 增量同步新增充值地址 & 读取已扫块高
    Job->>Node: 查询链上最新块高 (latest - confirmBlocks)
    Job->>Kafka: 投递待扫区块号至 {chain}_block_number
    Kafka-->>Worker: 消费区块号，拉取区块内交易列表
    Worker->>Kafka: 投递候选交易哈希至 {chain}_tx
    Kafka-->>Worker: 消费交易哈希，校验回执状态并匹配 Redis 充值地址/合约
    Worker->>Kafka: 命中平台充值地址，投递标准化报文至 {chain}_deposit
    Kafka-->>Worker: DepositTopicConsumerImpl 消费入账
    Worker->>DB: 写入 deposit + 行锁更新 account 余额 + 记录 account_transaction + 写入 notify(status=0)
    Job->>DB: NotifyService 轮询待通知记录 (status in 0,2)
    Job->>Hook: 发送 HMAC-SHA256 签名 Webhook (或执行本地 SPI)
    Hook-->>Job: 返回 {"code": 0}
    Job->>DB: 更新 notify.status = 1 (已完成)
```

### 3.2 提现增量拉取、离线签名与状态回推

```mermaid
sequenceDiagram
    participant Hook as 上游业务系统 (WithdrawLifecycleHook)
    participant Hot as 热钱包 (WithdrawServiceImpl)
    participant DB as MySQL (withdraw)
    participant Cold as 冷钱包 (wallet-cold)
    participant Node as 区块链 RPC 节点

    Hot->>DB: 查询本链最大 biz_id 作为增量游标
    Hot->>Hook: pullPendingWithdraws(chain, lastBizId)
    Hook-->>Hot: 返回待出金订单列表
    Hot->>DB: 幂等去重入库 withdraw (status = 0 SAVED)
    Hot->>DB: handleWithdraw 锁定状态为 1 (PENDING)，检查热钱包链上余额
    Hot->>Cold: POST /sign/{chain} (RSA 双层加密待签参数)
    Cold-->>Hot: 返回已签名原始交易 Hex
    Hot->>Node: 广播原始交易上链，获取 txHash
    Hot->>DB: 更新 withdraw.hash 及 status = 2 (HASHED)
    Hot->>Hook: pushWithdraw 回推 onWithdrawHashed(bizId, txHash)
    Hook-->>Hot: 返回 {"code": 0}
    Hot->>DB: 更新 withdraw.status = 3 (PUSHED)
```

### 3.3 充值账户自动归集与手续费补给

1. 定时任务调用 `CollectServiceImpl.collectAccount()`，遍历当前公链所有配置币种（`coin`），筛选 `account.balance >= coin.min_collect_amount` 的充值账户。
2. **主链币归集（`type = main`）**：实时估算链上 Gas 费用 `fee`，全额扣减账面余额归零并生成 `collect` 类型的 `account_transaction`，仅携带充值地址公开 `fromAddress` 请求冷库 Keystore V3 瞬态派生子私钥完成离线签名，将 `balance - fee` 全额归集至 `wallet.collectAddress` 并写入 `collect` 表。
3. **合约代币归集（`type = token`）**：先检查充值地址上的主链币余额是否足以支付合约转账 Gas（或 TRON 带宽/能量）；若主链币不足，自动由热钱包向该地址打入所需手续费并记录 `fee_transfer` 表，待下一周期 Gas 到账后执行代币归集。

---

## 4. 核心数据表字典

| 表名 | 用途 | 关键字段说明 |
| --- | --- | --- |
| `coin` | 币种与代币合约配置 | `chain_type`（主链）、`type`（`main` 主链币 / `token` 代币）、`address`（合约地址，主链币为 `"0"`）、`coin_decimals`、`min_collect_amount` |
| `address` | 托管充值地址池（零私钥） | `chain_type`、`address`（公开地址）、`hd_path`（BIP-44 / SLIP-0010 派生路径）、`key_fingerprint`（公钥指纹） |
| `account` | 地址资产分户账 | `coin_id`、`coin_name`、`address`、`balance`（支持 `FOR UPDATE` 行级锁更新） |
| `account_transaction` | 账变流水明细 | `account_id`、`type`（`deposit` / `collect`）、`ref_id`、`amount`、`real_amount`、`fee` |
| `deposit` | 链上充值记录 | `hash`（唯一索引幂等防重）、`from_address`、`to_address`、`amount`、`block_number`、`status` |
| `withdraw` | 链上提现记录 | `biz_id`（上游单号）、`transaction_type`（`0` 主链币 / `1` 代币）、`status`（`0` 已保存, `1` 上链中, `2` 已上链, `3` 已回推, `4` 待撤销, `5` 已撤销, `6` 余额不足） |
| `collect` | 资金归集记录 | `transaction_id`、`collect_from_address`、`collect_to_address`、`collect_amount`、`collect_hash` |
| `fee_transfer` | 归集 Gas 补给台账 | `account_id`、`from_address`（热钱包）、`to_address`、`amount`、`txid` |
| `notify` | 到账钩子异步投递表 | `url`、`params`（签名信封 JSON）、`status`（`0` 待通知, `1` 成功, `2` 重试中, `3` 超限终止）、`error_count` |
