# 系统架构与数据库表设计（通俗详解版）

这份文档帮你彻底搞清楚：**Wallet Central 为什么要拆成冷钱包和热钱包？一笔充币和提币在系统内部是怎么流转的？数据库里那 9 张表各自存了什么？**

---

## 1. 一张表看懂各个模块分别是干嘛的

| 模块名 | 通俗定位 | 具体干什么活？ |
| --- | --- | --- |
| **`wallet-cold`** | **冷钱包加密保险箱（核心重地）** | 唯一保管密钥的地方。负责生成 18 条链的充值地址、给提现和归集交易离线盖章签名，支持单签与 3 种多签模式。 |
| **`wallet-eth` / `wallet-tron` / `wallet-sol` 等 18 个模块** | **各条公链的热钱包打工人** | 每条公链一个独立程序，**身上没有任何私钥**。只负责：① 盯区块链看有没有人充钱；② 找冷钱包拿签名并把提现交易广播上链。 |
| **`wallet-evm-core`** | **EVM 公链通用模板** | 把 Polygon、Arbitrum、Optimism、Base、Avalanche 等兼容以太坊的公链抽成了公共模板，以后再加一条新 EVM 链只要写 10 行配置。 |
| **`wallet-service`** | **清结算总管家** | 所有公链共用的入账加钱、提现状态流转、零散资金自动归集、缺 Gas 自动打路费、以及跟上游业务发 Webhook 通知。 |
| **`wallet-dao` / `wallet-model` / `wallet-support`** | **数据库、协议与缓存底座** | 封装 MySQL 9 张账务表、Redis 缓存与分布式锁、Kafka 排队消费以及冷热通信双层 RSA 加密工具。 |

---

## 2. 私钥安全是怎么做到的？（就算数据库被拖库也不丢币）

很多自己写的小钱包把明文私钥（甚至简单加密的私钥）直接塞在数据库 `address` 表或者热钱包 `application.properties` 里——一旦公网服务器或数据库被黑客攻破，所有资金瞬间归零。

**Wallet Central 采用了真正的机构级“零私钥外泄”设计：**

1. **数据库与热钱包 100% 零私钥**
   - MySQL 的 `address` 表里**只存公开收款地址、派生路径编号（比如 `m/44'/60'/0'/0/5`）和公钥指纹**，连加密后的私钥都不存！
   - 18 个连公网的热钱包程序里也只配了公开地址。就算黑客把整库拖走、把热钱包机器拿走，也拿不到半个私钥。
2. **冷钱包 Keystore V3 密封保险箱**
   - 冷钱包 `wallet-cold` 只用一套主种子就能按国际标准（`BIP-32 / BIP-44 / SLIP-0010`）推导出全部 18 条链成千上万个地址的私钥。
   - 这套主种子平时用你的高强度主密码经过 **21 万次 `PBKDF2-HMAC-SHA512` + `AES-256-GCM`** 锁在 `0600` 权限的 `keystore.v3.json` 里。每次签名时只在内存里算出那一个子私钥，签完名毫秒级立刻清零内存（`Arrays.fill(0)`）。
3. **三种可配置多签保护（按配置随时切换）**
   - **`POLICY_QUORUM`（多人签字审批放行）**：主密码支持用 **Shamir 分片**拆给多个合伙人联合开锁；每笔出金必须集齐 `M` 位风控官各自的离线 `Ed25519` 签字才给盖章，链上零额外手续费。
   - **`ONCHAIN_MULTISIG`（链上原生多签）**：直接产出以太坊 **Safe 多签合约交易**、**波场原生账户权限多签**、**比特币 `3...` 开头 P2SH 多签脚本**、**Sui / Aptos / XRP 原生多签**。
   - **`TSS_MPC`（MPC 门限签名）**：把密钥拆成 `N` 份各自独立加密的分片文件（`mpc-shard-{i}.v3.json`），签交易时任意 `M` 个分片各算一半偏签名直接拼出合法签名，**全程在内存里也绝不还原完整私钥**！

---

## 3. 核心业务流程图

### 3.1 用户充币是怎么被扫到并通知你的？

为了防止区块链突然交易暴增把系统卡死或漏单，热钱包用 Kafka 分成了**“记块号 ➔ 筛交易 ➔ 入账发通知”**三步流水线：

```mermaid
sequenceDiagram
    participant Node as 区块链节点
    participant Hot as 热钱包扫链任务
    participant Kafka as Kafka 队列
    participant DB as MySQL 账务库
    participant Biz as 你的业务系统

    Hot->>Node: 1. 查询最新已确认的区块高度
    Hot->>Kafka: 2. 把待扫区块号放进 {链}_block_number 队列
    Kafka-->>Hot: 3. 拉出该区块里所有交易哈希，放进 {链}_tx 队列
    Kafka-->>Hot: 4. 检查收款方是不是我们的充值地址（查 Redis 秒级匹配）
    Hot->>Kafka: 5. 命中！把充值详情放进 {链}_deposit 队列
    Kafka-->>DB: 6. 同一个数据库事务内：写充值表 + 给分户账加余额 + 生成待发送通知
    Hot->>Biz: 7. 发送带 HMAC-SHA256 签名的充值到账 Webhook
    Biz-->>Hot: 8. 返回 {"code": 0}，通知状态标为“已完成”
```

### 3.2 用户提币是怎么安全打款上链的？

```mermaid
sequenceDiagram
    participant Biz as 你的业务系统
    participant Hot as 热钱包提现任务
    participant DB as MySQL (withdraw 表)
    participant Cold as 内网冷钱包 (8099)
    participant Node as 区块链节点

    Hot->>Biz: 1. 定时拉取审核通过的新提现单 (/hook/withdraw/pull)
    Biz-->>Hot: 2. 返回新提现单列表
    Hot->>DB: 3. 幂等存入 withdraw 表 (状态 0: 待处理)
    Hot->>DB: 4. 乐观锁抢占状态改为 1 (上链中)，防并发重复打款
    Hot->>Cold: 5. 双层 RSA 加密发送“未签名交易 + 公开出金地址”（无任何私钥传输）
    Note over Cold: 若开启 POLICY_QUORUM 多签且未凑够审批，<br/>返回 202 挂起等待风控官签字；<br/>审批通过（或单签/MPC/链上多签）后完成离线签名
    Cold-->>Hot: 6. 仅返回签好名的原始交易字节串
    Hot->>Node: 7. 广播上链，拿到链上 txHash
    Hot->>DB: 8. 保存 txHash，状态改为 2 (已上链)
    Hot->>Biz: 9. 回调通知你提现已汇出 (/hook/withdraw/push)
    Biz-->>Hot: 10. 返回 {"code": 0}，状态改为 3 (全部完成)
```

### 3.3 零散充值地址里的钱是怎么自动归集（含自动打 Gas）的？

1. 热钱包定时扫描 `account` 分户余额表，找出**余额 ≥ 该币种设定的最小归集金额（`min_collect_amount`）**的充值地址。
2. **如果是主链币（比如 ETH、TRX、SOL）**：直接算好当前链上手续费 `fee`，把 `余额 - fee` 干干净净全部转到你的冷钱包归集地址 `wallet.collectAddress`，分户账面清零。
3. **如果是代币（比如 USDT-ERC20、USDT-TRC20）**：
   - 先看这个充值地址上有没有足够的主链币（ETH / TRX）付路费；
   - **如果没路费**：热钱包自动先给它打一笔精准的 Gas 过去，并在 `fee_transfer` 表记一笔账；
   - **等下个周期路费到账了**：立刻把里面的 USDT 全额归集到你的冷钱包归集地址！

---

## 4. 数据库 9 张核心账务表字典（查库对账必看）

| 表名 | 大白话用途 | 核心字段说明 |
| --- | --- | --- |
| **`coin`** | **支持哪些币种与代币合约** | `chain_type`（哪条链）、`type`（`main` 主链币 / `token` 代币）、`address`（代币合约地址，主链币填 `"0"`）、`coin_decimals`（精度位数）、`min_collect_amount`（满多少自动归集） |
| **`address`** | **分配给用户的充值地址池** | `chain_type`、`address`（公开收款地址）、`hd_path`（冷钱包派生路径）、`key_fingerprint`（公钥指纹，**全表零私钥**） |
| **`account`** | **每个充值地址当前的余额** | `coin_id`、`coin_name`、`address`、`balance`（当前还没归集走的账面余额，带数据库行锁保护） |
| **`account_transaction`** | **余额变动会计流水** | 每笔 `deposit`（充值加钱）和 `collect`（归集扣钱）都会在这里留下一条不可篡改的账变记录 |
| **`deposit`** | **链上充值入账记录** | `hash`（链上交易哈希，防重唯一索引）、`from_address`、`to_address`、`amount`、`block_number`、`is_collect`（`0` 未归集 / `1` 已归集） |
| **`withdraw`** | **提现打款状态表** | `biz_id`（你业务系统的提现单号）、`address`、`amount`、`hash`、`status`（`0` 待处理, `1` 上链中, `2` 已上链, `3` 已回推给业务, `4` 待撤销, `5` 已撤销, `6` 热钱包余额不足） |
| **`collect`** | **自动归集汇总记录** | `collect_from_address`（哪个用户充值地址）、`collect_to_address`（归集到了哪个冷钱包地址）、`collect_amount`、`collect_hash` |
| **`fee_transfer`** | **归集垫付 Gas 台账** | 热钱包给缺路费的代币充值地址打过多少主链币 Gas，每一笔 `txid` 和金额都在这里可查 |
| **`notify`** | **发给业务系统的通知记录** | `url`、`params`（带签名的回调报文）、`status`（`0` 待发, `1` 成功, `2` 重试中, `3` 失败超 10 次暂停）、`error_count` |
