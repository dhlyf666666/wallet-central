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

## 2. 冷热钱包密码学信任边界

1. **私钥生成与静态存储加密**
   - 用户充值地址由 `wallet-cold` 生成（覆盖 `secp256k1` 与 `Ed25519` 双椭圆曲线体系），使用仅驻留于冷钱包内存的主密钥（经 `SHA-256` 派生 256-bit `AES` 密钥）对原始私钥加密，添加 `AES:` 前缀后写入 `address.private_key`。
   - 热钱包与数据库管理员即使读取 `address` 表，也无法还原明文私钥。
2. **冷热传输层双向非对称保护（`CoolWalletFormatParam`）**
   - 热钱包发起签名请求时：
     1. 将待签交易参数按字段字典序拼接，附加上共享混淆盐 `REQUEST_MD5_SIGN_KEY`，计算 `BCrypt` 摘要写入 `sign` 字段；
     2. 使用热钱包自身私钥 `REQUEST_PRIVATE_KEY` 执行内层 RSA 加密（身份认证，防伪造请求源）；
     3. 使用冷钱包公钥 `COOL_PUBLIC_KEY` 执行外层 RSA 加密（机密性保护，仅冷钱包可解）。
   - 冷钱包收到 `RequestData` 后执行逆向双层解密与 `BCrypt.checkpw` 校验，校验通过后在内存中解密 `AES:...` 私钥并完成离线签名（EVM EIP-155 RLP、Solana Ed25519 Wire、Sui Blake2b-256 Intent、Aptos BCS Ed25519、TON V4R2 BOC、XRPL SHA-512Half、TRON Protobuf、BTC/LTC/DOGE Double-SHA256、Filecoin Blake2b-256），仅向热钱包返回已签名的原始交易字节流。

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
2. **主链币归集（`type = main`）**：实时估算链上 Gas 费用 `fee`，扣减账面余额并生成 `collect` 类型的 `account_transaction`，携带数据库中的 `AES:...` 加密私钥请求冷钱包签名，将 `balance - fee` 全额归集至 `wallet.collectAddress` 并写入 `collect` 表。
3. **合约代币归集（`type = token`）**：先检查充值地址上的主链币余额是否足以支付合约转账 Gas（或 TRON 带宽/能量）；若主链币不足，自动由热钱包向该地址打入所需手续费并记录 `fee_transfer` 表，待下一周期 Gas 到账后执行代币归集。

---

## 4. 核心数据表字典

| 表名 | 用途 | 关键字段说明 |
| --- | --- | --- |
| `coin` | 币种与代币合约配置 | `chain_type`（主链）、`type`（`main` 主链币 / `token` 代币）、`address`（合约地址，主链币为 `"0"`）、`coin_decimals`、`min_collect_amount` |
| `address` | 托管充值地址池 | `chain_type`、`address`、`private_key`（冷钱包 `AES:...` 密文） |
| `account` | 地址资产分户账 | `coin_id`、`coin_name`、`address`、`balance`（支持 `FOR UPDATE` 行级锁更新） |
| `account_transaction` | 账变流水明细 | `account_id`、`type`（`deposit` / `collect`）、`ref_id`、`amount`、`real_amount`、`fee` |
| `deposit` | 链上充值记录 | `hash`（唯一索引幂等防重）、`from_address`、`to_address`、`amount`、`block_number`、`status` |
| `withdraw` | 链上提现记录 | `biz_id`（上游单号）、`transaction_type`（`0` 主链币 / `1` 代币）、`status`（`0` 已保存, `1` 上链中, `2` 已上链, `3` 已回推, `4` 待撤销, `5` 已撤销, `6` 余额不足） |
| `collect` | 资金归集记录 | `transaction_id`、`collect_from_address`、`collect_to_address`、`collect_amount`、`collect_hash` |
| `fee_transfer` | 归集 Gas 补给台账 | `account_id`、`from_address`（热钱包）、`to_address`、`amount`、`txid` |
| `notify` | 到账钩子异步投递表 | `url`、`params`（签名信封 JSON）、`status`（`0` 待通知, `1` 成功, `2` 重试中, `3` 超限终止）、`error_count` |
