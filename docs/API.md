# API 接口与业务集成参考手册

本文档提供 **Wallet Central** 冷钱包服务、业务回调协议（Webhook）、三模式多签治理及管理中台后端的标准接口规范与请求示例，适用于交易所、加密支付网关及数字资产托管系统的研发与集成对接。

---

## 目录

1. [业务集成交互总览](#1-业务集成交互总览)
2. [冷钱包地址派生接口（充值地址分配）](#2-冷钱包地址派生接口充值地址分配)
3. [上下游业务清结算 Webhook 契约](#3-上下游业务清结算-webhook-契约)
4. [冷钱包 Keystore V3 密钥库生命周期管理](#4-冷钱包-keystore-v3-密钥库生命周期管理)
5. [三模式多签与门限托管管理接口](#5-三模式多签与门限托管管理接口)
6. [管理中台（`wallet-central-admin`）REST 接口矩阵](#6-管理中台wallet-central-adminrest-接口矩阵)

---

## 1. 业务集成交互总览

上游业务系统（订单中心 / 账务核心）与钱包集群仅需通过 **4 个标准 HTTP 接口** 即可完成充提业务闭环：

| 业务环节 | 调用方向 | 接口路径 | 职责说明 |
| --- | --- | --- | --- |
| **① 分配充值地址** | **上游业务** ➔ **冷钱包** | `POST /cold/address/allocate` | 按指定公链实时派生新的用户专属充值地址；数据库仅持久化公开地址与 HD 路径，不存储任何私钥。 |
| **② 充值到账回调** | **热钱包** ➔ **上游业务** | `POST {base-url}/hook/deposit/arrive` | 链上充值交易达到设定确认块数并完成分户入账后，热钱包推送 `HMAC-SHA256` 签名通知触发上游用户入账。 |
| **③ 提现订单拉取** | **热钱包** ➔ **上游业务** | `POST {base-url}/hook/withdraw/pull` | 各公链热钱包按游标增量拉取上游已风控审核通过的待出金订单，并请求冷钱包完成离线签名与链上广播。 |
| **④ 提现哈希回推** | **热钱包** ➔ **上游业务** | `POST {base-url}/hook/withdraw/push` | 提现交易成功广播上链后，热钱包主动回传链上交易哈希（`txHash`），上游据此更新提现单终态。 |

> **碎片资金归集说明**：用户充值地址内的沉淀资金由系统后台自动完成归集。当分户账面余额达到币种配置的最小归集阈值（`min_collect_amount`）时，热钱包自动检测原生 Gas 余额；若合约代币地址缺乏原生手续费，系统自动由热钱包划转精准 Gas 补给，待确认后自动签名归集至预设的冷钱包归集地址。

---

## 2. 冷钱包地址派生接口（充值地址分配）

冷钱包服务（`wallet-cold`）默认监听内网 `http://127.0.0.1:8099`。

### 2.1 实时分配单个充值地址

- **请求路径**：`POST /cold/address/allocate`
- **支持的 `chainType`（18 条公链标识）**：
  `ETH` · `BNB` · `POLYGON` · `ARB` · `OP` · `BASE` · `AVAX` · `TRX` · `SOL` · `SUI` · `APT` · `TON` · `XRP` · `BTC` · `LTC` · `DOGE` · `FIL` · `ALEO`

**请求示例：**
```bash
curl -X POST http://127.0.0.1:8099/cold/address/allocate \
  -H "Content-Type: application/json" \
  -d '{"chainType": "TRX"}'
```

**响应示例：**
```json
{
  "code": 200,
  "message": "success",
  "data": {
    "id": 2130504865645445121,
    "chainType": "TRX",
    "address": "TQ9x8rW7yK3mN2vL5pJ4dH6sF8gA1zB2cD",
    "hdPath": "m/44'/195'/0'/0/1",
    "keyFingerprint": "a8c91e304f2b7d11"
  }
}
```
> 同一公链地址支持同时接收该链原生主币及所有已登记的同链标准代币（例如同一 `ETH` 地址支持 `ETH` 与各类 `ERC-20` 代币；同一 `TRX` 地址支持 `TRX` 与 `TRC-20` 代币）。

### 2.2 批量预派生充值地址池

- **请求路径**：`POST /cold/address/generate`（单次上限 `100` 个）

```bash
curl -X POST http://127.0.0.1:8099/cold/address/generate \
  -H "Content-Type: application/json" \
  -d '{"chainType": "ETH", "count": 50}'
```

### 2.3 查询 18 条公链热钱包公开出金地址

各公链热钱包出金与 Gas 补给账户由冷钱包在 `account = 1` 分支（`m/44'/{coinType}'/1'/...`）确定性派生。部署热钱包节点前，可通过该接口获取各公链热钱包公开地址以配置环境变量及注入备付金：

- **请求路径**：`GET /cold/address/hot-wallets`

```bash
curl -s http://127.0.0.1:8099/cold/address/hot-wallets
```

**响应示例：**
```json
{
  "code": 200,
  "message": "success",
  "data": {
    "ETH": "0x281Bd61f16Ba2E3f9006cE2431334C9E01d9C77B",
    "TRX": "TW6GQk8pM3vA1sL9dK2xR5nB7jF4hY8uZp",
    "SOL": "5fN8kR2wP9mX4vL7qT3cJ6bH1yG8dA2sE9uK4pW1zM3n",
    "BTC": "19eA3xK7mP2vL8qW4nJ6rT1bF5dH9sY3cZ"
  }
}
```

---

## 3. 上下游业务清结算 Webhook 契约

在热钱包节点配置上游服务基础地址与签名密钥后，自动启用双向清结算 Webhook（完整多语言验签实现详见 **[docs/HOOK_SPI.md](./HOOK_SPI.md)**）：

```properties
wallet.hook.enabled=true
wallet.hook.app-id=my-exchange-prod
wallet.hook.secret=YOUR_256_BIT_HMAC_SHARED_SECRET
wallet.hook.base-url=http://internal-biz-gateway:9000
```

### 3.1 统一报文信封与 `HMAC-SHA256` 验签规则

所有请求均使用 `POST`（`Content-Type: application/json`），附带请求头 `X-Wallet-App-Id`：
```json
{
  "appId": "my-exchange-prod",
  "chain": "TRX",
  "eventType": "DEPOSIT_ARRIVED",
  "timestamp": 1733683200000,
  "nonce": "8f3c1e7b9a4d4c20b1e2f3a4b5c6d7e8",
  "sign": "d9e9827e01f4d6e0fa245d98772d25a1008dd00c8aa079cccda1cfb843ed9e41",
  "data": {}
}
```
**签名构造规范**：
1. 将 `data` 按键名 ASCII 字典序升序序列化为紧凑无空白 JSON 字符串 `payloadJson`（`data` 为 `null` 时取 `""`）；
2. 以竖线连接：`appId|chain|eventType|timestamp|nonce|payloadJson`；
3. 使用 `wallet.hook.secret` 计算 `HMAC-SHA256` 小写十六进制摘要并与 `sign` 进行常量时间比对（建议同时校验 `|now - timestamp| <= 300000 ms` 时间窗与 `nonce` 防重放）。

---

### 3.2 充值到账回调：`POST /hook/deposit/arrive`

- **`eventType`**：`DEPOSIT_ARRIVED`
- **`data` 载荷结构**：
```json
{
  "depositId": 2130381458975092737,
  "chainType": "TRX",
  "symbol": "USDT",
  "transactionType": 1,
  "fromAddress": "TFromUserWalletAddress...",
  "address": "TQ9x8rW7yK3mN2vL5pJ4dH6sF8gA1zB2cD",
  "amount": 100.5,
  "contractAddress": "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t",
  "txid": "9f8e7d6c5b4a3f2e1d0c9b8a7f6e5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a9f8e",
  "blockHeight": 68123456
}
```
  - `transactionType`：`0` 为主链原生资产，`1` 为合约代币资产。
  - `amount`：已按币种精度标准化后的十进制金额。
  - **幂等性要求**：上游接收端须以 `(chainType, txid, address)` 作为唯一幂等键防止重复入账。
- **标准确认响应**：`{ "code": 0, "message": "success", "data": true }`（`code` 为 `0` 或 `200` 均视为投递成功；异常响应将进入持久化退避重试队列，最多自动重试 10 次，支持管理中台人工重置重推）。

---

### 3.3 待处理提现单增量拉取：`POST /hook/withdraw/pull`

- **`eventType`**：`WITHDRAW_PULL`
- **请求 `data` 结构**：`{ "lastId": 1000, "limit": 50 }`（外层 `chain` 字段标识当前拉取的公链，如 `"TRX"`）。
- **上游响应结构**：返回归属该 `chain`、已完成业务审核且业务主键 `id > lastId` 的待出金订单列表（按 `id` 升序排列）：
```json
{
  "code": 0,
  "message": "success",
  "data": [
    {
      "id": 1001,
      "chainType": "TRX",
      "transactionType": 1,
      "address": "TUserWithdrawTargetAddress...",
      "realMoney": 50.0,
      "contractAddress": "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
    }
  ]
}
```
  - 原生主币出金：`transactionType = 0`，`contractAddress = "0"`。
  - 合约代币出金：`transactionType = 1`，`contractAddress` 填写已登记在 `coin` 表中的代币合约地址。

---

### 3.4 提现广播上链哈希回推：`POST /hook/withdraw/push`

- **`eventType`**：`WITHDRAW_PUSH`
- **`data` 载荷结构**：
```json
{
  "bizId": 1001,
  "withdrawId": 2130381456424955905,
  "address": "TUserWithdrawTargetAddress...",
  "amount": 50.0,
  "hash": "a1b2c3d4e5f6..."
}
```
- **标准确认响应**：`{ "code": 0, "message": "success", "data": true }`（热钱包确认后将提现单状态由 `2 HASHED` 更新为 `3 PUSHED`）。

---

### 3.5 提现撤销回调：`POST /hook/withdraw/cancel`

- **`eventType`**：`WITHDRAW_CANCEL`
- **触发条件**：运维或风控人员在管理中台将尚未上链广播的挂起提现单置为 `4 (WAIT_CANCEL)` 时触发，通知上游业务系统解冻并退回用户资产。
- **`data` 载荷结构**：`{ "id": 1001, "withdrawId": 2130381456424955905, "reason": "CANCELLED_BY_WALLET" }`
- **标准确认响应**：`{ "code": 0, "message": "success", "data": true }`。

---

## 4. 冷钱包 Keystore V3 密钥库生命周期管理

冷钱包采用 **Encrypted Keystore V3**（`PBKDF2-HMAC-SHA512` 210,000 次迭代 + `AES-256-GCM` 认证加密，文件权限 `0600`）密封 512-bit 主种子。除只读状态查询外，所有变更操作均需携带管理员鉴权头 `X-Cold-Admin-Token`（对应环境变量 `COLD_ADMIN_TOKEN`）。

### 4.1 查询冷钱包密钥库运行状态

```bash
curl -s http://127.0.0.1:8099/cold/vault/status | jq .
```

### 4.2 初始化密钥库（首次部署）

支持由冷钱包内部 CSPRNG 生成全新主种子，或导入离线备份的 BIP-39 助记词：

```bash
# 方式 A：自动生成全新随机主种子并加密落盘
curl -X POST http://127.0.0.1:8099/cold/vault/init \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"passphrase": "YOUR_STRONG_VAULT_PASSPHRASE"}'

# 方式 B：导入既有 BIP-39 助记词初始化
curl -X POST http://127.0.0.1:8099/cold/vault/init \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{
    "passphrase": "YOUR_STRONG_VAULT_PASSPHRASE",
    "mnemonic": "word1 word2 word3 ... word12"
  }'
```

### 4.3 进程重启后内存解锁

生产环境推荐不在磁盘或环境变量中留存静态口令；冷钱包启动后默认处于 `SEALED` 密封态，通过接口注入主口令将种子解封至易失内存：

```bash
curl -X POST http://127.0.0.1:8099/cold/vault/unlock \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"passphrase": "YOUR_STRONG_VAULT_PASSPHRASE"}'
```

### 4.4 紧急风控锁定（内存密钥清零）

应急响应时调用该接口可立即擦除冷钱包内存中的主种子与派生上下文，阻断全部离线签名操作：

```bash
curl -X POST http://127.0.0.1:8099/cold/vault/lock \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}"
```

---

## 5. 三模式多签与门限托管管理接口

冷钱包支持通过 `cold.multisig.mode`（全局默认）与 `cold.multisig.chain-modes.<CHAIN>`（按公链独立覆盖）配置以下托管签名策略：

| 策略标识 | 技术架构说明 | 链上额外 Gas | 适用业务场景 |
| --- | --- | :---: | --- |
| **`SINGLE`** *(默认)* | 基于冷钱包 Keystore V3 的 1-of-1 自动化 HD 离线签名 | 无 | 高频小额热钱包自动化出金 |
| **`POLICY_QUORUM`** | Shamir 门限分片协同解锁 + 全 18 链 `M-of-N` 风控审批员离线 `Ed25519` 数字签名仲裁放行 | **无** | 18 条异构公链统一多级风控审批与大额出金管控 |
| **`ONCHAIN_MULTISIG`** | 区块链原生协议或智能合约多签（EVM Safe EIP-712 / TRON 账户权限多签 / BTC-LTC-DOGE BIP-67 P2SH / Sui `0x03` / Aptos `0x01` / XRPL `SMT`） | 依公链协议 | 链上公开可审计的机构财库与多方共管账户 |
| **`TSS_MPC`** | $(t, n)$ 门限密码学签名（Threshold `secp256k1` ECDSA + Threshold `Ed25519` FROST），各分片独立加密存储，**内存中全程不重构完整私钥** | **无** | 机构级零单点密钥暴露的高安全全链托管 |

---

### 5.1 查询与动态更新多签策略配置

```bash
# 1. 查询全局与各公链当前生效的多签模式、M-of-N 阈值及分片状态
curl -s http://127.0.0.1:8099/cold/multisig/config | jq .

# 2. 运行期热更新多签配置（示例：全局 SINGLE，ETH 启用 TSS_MPC，TRX 启用 ONCHAIN_MULTISIG，SOL 启用 POLICY_QUORUM）
curl -X PUT http://127.0.0.1:8099/cold/multisig/config \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{
    "mode": "SINGLE",
    "threshold": 2,
    "totalSigners": 3,
    "chainModes": {
      "ETH": "TSS_MPC",
      "TRX": "ONCHAIN_MULTISIG",
      "SOL": "POLICY_QUORUM"
    }
  }'
```

---

### 5.2 Shamir 门限秘密分片拆分与多保管人协同解锁

基于有限域 $\text{GF}(2^8)$ Shamir 秘密共享算法，将冷钱包主口令拆分为 `N` 份带校验和的独立分片（`SSS1-M-N-X-HEX-CHECKSUM`）分发给不同密钥保管人；任意 `M` 名保管人分别提交分片即可完成内存协同解锁，解锁后暂存分片自动清零销毁：

```bash
# 1. 初始化密钥库并将主口令拆分为 2-of-3 分片，拆分完成后立即锁定冷钱包
curl -X POST http://127.0.0.1:8099/cold/vault/shamir/split \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"threshold": 2, "totalShares": 3, "initializeVault": true, "lockImmediately": true}'

# 2. 保管人 1 提交分片（返回 unlocked: false, collectedShares: 1）
curl -X POST http://127.0.0.1:8099/cold/vault/shamir/unlock-share \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"custodianId": "custodian-1", "share": "SSS1-2-3-1-..."}'

# 3. 保管人 3 提交分片（达到门限 2/3，返回 unlocked: true，冷钱包完成内存解锁）
curl -X POST http://127.0.0.1:8099/cold/vault/shamir/unlock-share \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"custodianId": "custodian-3", "share": "SSS1-2-3-3-..."}'
```

---

### 5.3 模式一（`POLICY_QUORUM`）审批员注册与离线签名仲裁

```bash
# 1. 注册风控审批员公钥（若省略 ed25519PubKeyHex，冷钱包将辅助生成密钥对并一次性返回私钥供审批员离线保存，冷钱包仅留存公钥）
curl -X POST http://127.0.0.1:8099/cold/multisig/approvers \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"approverId": "risk-officer-1"}'

# 2. 查询待多签仲裁提案列表
curl -s "http://127.0.0.1:8099/cold/multisig/proposals?status=PENDING_QUORUM" | jq .

# 3. 审批员对标准待签原文 "WALLET_CENTRAL_QUORUM_V1:{chainType}:{fromAddress_lowercase}:{proposalId}" 执行离线 Ed25519 签名后提交：
curl -X POST "http://127.0.0.1:8099/cold/multisig/proposals/${PROPOSAL_ID}/approve" \
  -H "Content-Type: application/json" \
  -d '{
    "approverId": "risk-officer-1",
    "signatureHex": "128_HEX_CHARS_ED25519_SIGNATURE"
  }'
# 集齐 M 个有效审批员签名后，提案流转为 APPROVED_READY，热钱包下一调度周期将自动完成签名获取与链上广播，同时提案一次性核销为 EXECUTED。

# 4. 驳回异常出金提案
curl -X POST "http://127.0.0.1:8099/cold/multisig/proposals/${PROPOSAL_ID}/reject" \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"approverId": "risk-officer-1", "reason": "RISK_POLICY_REJECTED"}'
```

---

### 5.4 模式二（`ONCHAIN_MULTISIG`）链上原生多签账户元数据导出

导出各公链原生多签地址、共签人公钥列表、P2SH 赎回脚本或链上权限配置报文：

```bash
# 导出 TRON 多签主账户及 AccountPermissionUpdateContract 权限配置报文
curl -s "http://127.0.0.1:8099/cold/multisig/onchain/account?chainType=TRX" | jq .

# 导出 BTC BIP-67 P2SH 多签地址 (3...) 与 OP_CHECKMULTISIG 赎回脚本 (redeemScriptHex)
curl -s "http://127.0.0.1:8099/cold/multisig/onchain/account?chainType=BTC" | jq .

# 支持 ETH / BNB / SUI / APT / XRP 等全部公链多签描述符查询
curl -s "http://127.0.0.1:8099/cold/multisig/onchain/account?chainType=SUI" | jq .
```

---

### 5.5 模式三（`TSS_MPC`）门限分片监控与密钥生成

```bash
# 1. 查询 MPC 分片在线健康状态、门限就绪情况及受管门限账户列表
curl -s http://127.0.0.1:8099/cold/multisig/mpc/status | jq .

# 2. 执行分布式密钥分片生成（DKG）创建全新 MPC 账户（或传入已有 address 平滑拆分为独立加密分片）
curl -X POST http://127.0.0.1:8099/cold/multisig/mpc/keygen \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"chainType": "ETH"}'

# 3. 切换指定分片节点在线/离线状态（用于分片维护或 (t, n) 容错演练）
curl -X POST http://127.0.0.1:8099/cold/multisig/mpc/shard-state \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"shardIndex": 3, "online": false}'
```

---

## 6. 管理中台（`wallet-central-admin`）REST 接口矩阵

管理中台后端默认监听 `http://127.0.0.1:8080`，采用 `Spring Security + JWT` 鉴权（请求头携带 `Authorization: Bearer <token>`）：

| 业务领域 | 接口前缀 | 权限标识前缀 | 核心功能说明 |
| --- | --- | --- | --- |
| **币种与合约治理** | `/wallet/coin` | `wallet:coin:*` | 动态维护各公链原生主币（`main`）与代币合约（`token`）地址、精度、确认数及最小归集阈值，免重启实时生效。 |
| **托管地址池** | `/wallet/address` | `wallet:address:*` | 多维度检索冷钱包已派生的 18 链用户充值地址、HD 路径与公钥指纹。 |
| **分户资产账本** | `/wallet/account` | `wallet:account:*` | 审计各充值地址分户实时账面余额与资产分布，支持导出财务对账 Excel 报表。 |
| **链上充值审计** | `/wallet/deposit` | `wallet:deposit:*` | 检索充值交易哈希、来源/目标地址、区块高度、入账金额与归集状态标记。 |
| **提现清结算监控** | `/wallet/withdraw` | `wallet:withdraw:*` | 监控提现状态机流转（`SAVED` / `PENDING` / `HASHED` / `PUSHED` / `BALANCE_NOT_ENOUGH`），支持异常单人工撤销。 |
| **资金归集台账** | `/wallet/collect` | `wallet:collect:*` | 审计由用户充值分户向冷钱包归集地址发起的链上归集交易与金额。 |
| **Gas 补给台账** | `/wallet/transfer` | `wallet:transfer:*` | 审计热钱包为代币充值地址自动划转的原生主链币 Gas 手续费明细。 |
| **复式账变流水** | `/wallet/transaction` | `wallet:transaction:*` | 核对每笔充值入账（`deposit`）与资金归集（`collect`）对应的分户余额变动与链上手续费。 |
| **Webhook 投递管理** | `/wallet/notify` | `wallet:notify:*` | 审计上游充值到账回调响应报文与重试计数，支持失败记录一键重置重推。 |
| **冷钱包多签治理** | `/wallet/multisig` | `wallet:address:*` / `admin` | RBAC 管控的冷钱包多签配置查询/切换、待审提案查询与签名提交、链上多签描述符及 MPC 状态代理接口。 |
