# 接口与业务对接全手册（通俗实战版）

本文档用**最直白的语言 + 可直接复制运行的请求示例**，把 Wallet Central 的所有核心接口一次讲清楚。无论你的主业务系统是用 **Java、Go、Node.js、Python 还是 PHP** 写的，照着下面对接即可跑通完整的充币、提币、自动归集与多签审批。

---

## 目录

1. [先花 1 分钟看懂：你的业务系统要对接哪 4 件事？](#1-先花-1-分钟看懂你的业务系统要对接哪-4-件事)
2. [接口一：给用户分配充值地址（冷钱包地址接口）](#2-接口一给用户分配充值地址冷钱包地址接口)
3. [接口二：接收充值到账通知 & 让钱包自动处理提现（业务 Webhook）](#3-接口二接收充值到账通知--让钱包自动处理提现业务-webhook)
4. [接口三：冷钱包保险箱（初始化 / 开锁 / 紧急锁死）](#4-接口三冷钱包保险箱初始化--开锁--紧急锁死)
5. [接口四：三种多签模式配置、多人分片开锁与提现审批](#5-接口四三种多签模式配置多人分片开锁与提现审批)
6. [接口五：运营管理后台（`wallet-central-admin`）常用接口速查](#6-接口五运营管理后台wallet-central-admin常用接口速查)

---

## 1. 先花 1 分钟看懂：你的业务系统要对接哪 4 件事？

整个钱包系统跑起来之后，你的业务系统（比如交易所订单服务、商城收银台）日常只需要和钱包做 **4 次对话**：

| 业务场景 | 谁调谁？ | 调哪个接口？ | 大白话说明 |
| --- | --- | --- | --- |
| **① 用户点“充币”** | **你的业务** ➔ 调 **冷钱包** | `POST /cold/address/allocate` | 告诉冷钱包“给我来一个 `TRX`（或 `ETH`）新地址”，拿返回的地址给用户展示收款二维码，并绑定到你自己的用户表里。 |
| **② 用户充币到账了** | **热钱包** ➔ 调 **你的业务** | `POST {你的域名}/hook/deposit/arrive` | 热钱包扫到链上收款确认后，主动发 HTTP 通知告诉你“哪个地址收到了多少钱、交易哈希是多少”，你验个签就给用户加余额。 |
| **③ 用户申请“提币”** | **热钱包** ➔ 调 **你的业务** | `POST {你的域名}/hook/withdraw/pull` | 你审核通过用户的提币单后存你自己的库；热钱包每隔几秒来问你“有没有新提币单？”，拉走后自动去冷钱包签名并打款上链。 |
| **④ 提币打款成功了** | **热钱包** ➔ 调 **你的业务** | `POST {你的域名}/hook/withdraw/push` | 交易广播上链拿到 `txHash` 后，热钱包主动回调告诉你“单号 `1001` 已经打出去了，链上哈希是 `0x...`”，你把订单改成“已完成”。 |

> **那用户充值地址里的钱散落在几千个地址里怎么办？**
> 你完全不用管！钱包内置了**自动归集**任务：只要某个充值地址里的余额达到你在后台设定的“最小归集金额”（比如 `10 USDT`），钱包会自动判断它够不够手续费——不够就先从热钱包打一点点主链币过去当路费，然后自动把钱全部汇总到你的冷钱包归集地址。

---

## 2. 接口一：给用户分配充值地址（冷钱包地址接口）

冷钱包（`wallet-cold`）默认运行在内网 `http://127.0.0.1:8099`。
> **安全提示**：生成的新地址在 MySQL 数据库里**只存公开地址和派生编号，不存任何私钥**。只有冷钱包里的加密保险箱能算出它的签名。

### 2.1 实时分配 1 个新充值地址（最常用）

- **请求方式**：`POST /cold/address/allocate`
- **支持的 `chainType`（18 条公链代号）**：
  `ETH` · `BNB` · `POLYGON` · `ARB` · `OP` · `BASE` · `AVAX` · `TRX` · `SOL` · `SUI` · `APT` · `TON` · `XRP` · `BTC` · `LTC` · `DOGE` · `FIL` · `ALEO`

**调用示例：**
```bash
curl -X POST http://127.0.0.1:8099/cold/address/allocate \
  -H "Content-Type: application/json" \
  -d '{"chainType": "TRX"}'
```

**返回结果：**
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
你只需要把 `data.address` 存进你的用户表展示给前端用户即可（注意：同一个 `ETH` 地址天然可以同时收主链 `ETH` 和该链上的 `USDT-ERC20` 等所有代币；同一个 `TRX` 地址也可以同时收 `TRX` 和 `USDT-TRC20`）。

### 2.2 批量预生成一批充值地址（适合提前建地址池）

- **请求方式**：`POST /cold/address/generate`（单次最多 `100` 个）

```bash
curl -X POST http://127.0.0.1:8099/cold/address/generate \
  -H "Content-Type: application/json" \
  -d '{"chainType": "ETH", "count": 50}'
```

### 2.3 查看全部 18 条链的热钱包出金地址

部署热钱包时，你需要知道每条链用来付提现和垫付手续费的“热钱包地址”是多少（好往里面充备付金，并配到热钱包的启动参数里）：

- **请求方式**：`GET /cold/address/hot-wallets`

```bash
curl -s http://127.0.0.1:8099/cold/address/hot-wallets
```

**返回结果示例：**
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

## 3. 接口二：接收充值到账通知 & 让钱包自动处理提现（业务 Webhook）

只要在热钱包配置文件（或环境变量）里填上你的业务系统地址和签名密钥，热钱包就会自动跟你的系统通信：

```properties
wallet.hook.enabled=true
wallet.hook.app-id=my-business-app
wallet.hook.secret=换成你自己随机生成的复杂密钥字符串
wallet.hook.base-url=http://你的业务内网地址:9000
```

配置好上面 4 行后，你只需要在自己的业务系统里写下面 **4 个简单的 POST 接口**（完整多语言验签代码见 **[docs/HOOK_SPI.md](./HOOK_SPI.md)**）：

### 3.1 所有回调统一的报文外壳与验签方法

钱包发给你的所有请求，外层 JSON 都长这样：
```json
{
  "appId": "my-business-app",
  "chain": "TRX",
  "eventType": "DEPOSIT_ARRIVED",
  "timestamp": 1733683200000,
  "nonce": "8f3c1e7b9a4d4c20b1e2f3a4b5c6d7e8",
  "sign": "d9e9827e01f4d6e0fa245d98772d25a1008dd00c8aa079cccda1cfb843ed9e41",
  "data": { ...具体业务数据... }
}
```
**怎么验证这个请求真是你的钱包发来的（防伪造）？**
1. 把 `data` 按**字段名英文字母升序**转成紧凑不带空格的 JSON 字符串（如果 `data` 为空就是 `""`）；
2. 用竖线 `|` 拼起来：`appId|chain|eventType|timestamp|nonce|紧凑data字符串`；
3. 用 `wallet.hook.secret` 算 `HMAC-SHA256` 小写十六进制，跟报文里的 `sign` 一致就是合法的！

---

### 3.2 你要实现的接口 A：充值到账通知 `POST /hook/deposit/arrive`

当用户往充值地址转了币、并且区块确认数达标后，钱包调用此接口。

- **钱包发给你的 `data` 内容**：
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
  - `transactionType`：`0` 表示主链币（如 `TRX`、`ETH`），`1` 表示代币（如 `USDT`）。
  - `address`：收款充值地址（去你的用户表查这个地址属于哪个用户）。
  - `amount`：**已经按精度换算好的真实金额**（比如 `100.5` 就是 `100.5` 个币，不需要你再除以 $10^{18}$ 或 $10^6$！）。
  - **防重复加钱提醒**：一定要在你的业务表里用 `(chainType, txid, address)` 做唯一索引幂等判断！如果这笔已经加过钱了，直接返回成功即可。

- **你返回给钱包的 JSON**（`code` 返回 `0` 或 `200` 都算成功；如果你挂了或返回报错，钱包会自动最多重试 10 次，也可以在后台点“一键重推”）：
```json
{ "code": 0, "message": "success", "data": true }
```

---

### 3.3 你要实现的接口 B：待打款提现单拉取 `POST /hook/withdraw/pull`

热钱包每隔几秒来拉取“已通过你内部审核、等待打款”的提现单。

- **钱包发给你的请求（注意外层 `chain` 字段代表来拉哪条链的单子，比如 `"chain": "TRX"`）**：
```json
{
  "appId": "my-business-app",
  "chain": "TRX",
  "eventType": "WITHDRAW_PULL",
  "timestamp": 1733683210000,
  "nonce": "...",
  "sign": "...",
  "data": {
    "lastId": 1000,
    "limit": 50
  }
}
```
- **你要做的查询**：去你自己的提现表查 `chain_type = 'TRX'` 且 `审核已通过` 且 `订单ID > 1000` 的前 `50` 条记录返回（注意 `id` 必须是递增的数字长整型）：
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
  - 如果是提主链币（如 `ETH` / `TRX`），`transactionType` 填 `0`，`contractAddress` 填 `"0"`。
  - 如果是提代币（如 `USDT`），`transactionType` 填 `1`，`contractAddress` 填该代币的合约地址（需提前在钱包后台【币种配置】里添加过该合约）。

---

### 3.4 你要实现的接口 C：提现打款完成回传哈希 `POST /hook/withdraw/push`

钱包签名并把交易广播到区块链网络拿到 `txHash` 后，立即调用此接口通知你：

- **钱包发给你的 `data` 内容**：
```json
{
  "bizId": 1001,
  "withdrawId": 2130381456424955905,
  "address": "TUserWithdrawTargetAddress...",
  "amount": 50.0,
  "hash": "a1b2c3d4e5f6..."
}
```
  - `bizId` 就是刚才你在 `pull` 接口里传给钱包的订单号 `1001`；`hash` 就是区块链浏览器可查的交易哈希！
- **你返回给钱包**：`{ "code": 0, "message": "success", "data": true }`。

---

### 3.5 你要实现的接口 D：异常提现单取消通知 `POST /hook/withdraw/cancel`

如果热钱包余额不足挂起，运维人员在钱包管理后台人工点击了“撤销提现”，钱包会调用此接口让你把用户的冻结余额退回去：

- **钱包发给你的 `data` 内容**：
```json
{
  "id": 1001,
  "withdrawId": 2130381456424955905,
  "reason": "CANCELLED_BY_WALLET"
}
```
- **你返回给钱包**：`{ "code": 0, "message": "success", "data": true }`。

---

## 4. 接口三：冷钱包保险箱（初始化 / 开锁 / 紧急锁死）

冷钱包把主种子加密锁在一个本地 `0600` 权限的 `keystore.v3.json` 保险箱文件里。除了查看状态外，所有管理接口都必须在请求头里带上管理员令牌 `X-Cold-Admin-Token`（对应冷钱包环境变量 `COLD_ADMIN_TOKEN`）。

### 4.1 查看冷钱包保险箱状态（是否已初始化、是否已开锁、当前多签模式）

```bash
curl -s http://127.0.0.1:8099/cold/vault/status | jq .
```

### 4.2 首次部署初始化保险箱

你可以让系统自动随机生成一套全新高强度主密钥，也可以传入你线下备份好的 12/24 词 BIP-39 助记词：

```bash
# 方式 A：自动随机生成全新主种子并用密码锁入保险箱
curl -X POST http://127.0.0.1:8099/cold/vault/init \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"passphrase": "设置一个至少12位的高强度保险箱主密码"}'

# 方式 B：用你已有的助记词初始化
curl -X POST http://127.0.0.1:8099/cold/vault/init \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{
    "passphrase": "设置一个至少12位的高强度保险箱主密码",
    "mnemonic": "word1 word2 word3 ... word12"
  }'
```

### 4.3 服务器重启后输入密码开锁

生产环境建议不要把主密码写在磁盘配置文件里。冷钱包每次重启后处于“密封锁定态（SEALED）”，运维调用一次开锁接口把密钥解入内存即可正常工作：

```bash
curl -X POST http://127.0.0.1:8099/cold/vault/unlock \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"passphrase": "你的保险箱主密码"}'
```

### 4.4 紧急风控一键锁死（立刻清空内存密钥）

发现任何异常可疑提现时，调用锁死接口，冷钱包会立刻把内存里的主种子擦除清零，一切签名瞬间停止：

```bash
curl -X POST http://127.0.0.1:8099/cold/vault/lock \
  -H "X-Cold-Admin-Token: 你的管理员令牌"
```

---

## 5. 接口四：三种多签模式配置、多人分片开锁与提现审批

### 先用大白话搞懂 3 种多签模式怎么选：

- **`SINGLE`（单签，默认）**：全自动秒级签名打款，不需要人工点同意。适合日常小额热钱包。
- **`POLICY_QUORUM`（多人审批放行多签）**：**就像银行金库双人刷卡**——所有 18 条链通用，且**链上不花一分钱额外手续费**！热钱包来请求签名时，冷钱包先把单子拦下来生成“待批提案”，必须有至少 `M` 个风控负责人用各自的审批密钥签字同意，冷钱包才会放行这笔交易。
- **`ONCHAIN_MULTISIG`（链上原生多签）**：**就像区块链上公开透明的联名账户**——比如波场（TRON）原生权限多签、以太坊 Safe 多签合约、比特币 `3` 开头的 P2SH 多签地址。在区块链浏览器上所有人都能看到这笔交易盖了 2 个或 3 个人的章。
- **`TSS_MPC`（MPC 无完整私钥门限签名）**：**就像把一把钥匙掰成 3 瓣分装在 3 个独立加密盒里**——平时签交易时，任意 2 瓣各自算一半签名拼在一起就能直接上链，**全程哪怕在内存里也从来不会拼出完整私钥**，而且链上看起来跟普通单签一模一样，不花额外 Gas！

> 最灵活的是：**你可以全局设一种默认模式，同时给不同公链单独指定不同模式**（比如 `TRX` 用波场原生多签、`ETH` 用 MPC、`TON` 用多人审批放行）！

---

### 5.1 查看与动态切换多签模式

```bash
# 1. 查看当前多签配置与各条链生效的模式
curl -s http://127.0.0.1:8099/cold/multisig/config | jq .

# 2. 动态修改多签配置（例如全局 2-of-3，ETH 走 MPC，TRX 走链上原生多签，SOL 走审批放行）
curl -X PUT http://127.0.0.1:8099/cold/multisig/config \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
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

### 5.2 把保险箱密码拆给多个合伙人保管（Shamir 多人联合开锁）

不想让某一个运维单独知道冷钱包主密码？可以把主密码拆成比如 **3 份（`SSS1-...`），3 个合伙人每人拿 1 份**。任何人单独拿 1 份完全没用；重启机器时，只要任意 **2 个人**各自调用一次提交接口，冷钱包自动在内存里开锁并立刻销毁分片！

```bash
# 1. 初始化保险箱并把密码拆成 2-of-3 共 3 份分片，拆完立刻锁上冷钱包
curl -X POST http://127.0.0.1:8099/cold/vault/shamir/split \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"threshold": 2, "totalShares": 3, "initializeVault": true, "lockImmediately": true}'
# 返回的 data.shares 里会有 3 条 "SSS1-2-3-1-..." 分片字符串，分别发给 3 位保管人保存

# 2. 需要开锁时：第 1 位保管人提交自己的分片（此时返回 unlocked: false, collectedShares: 1）
curl -X POST http://127.0.0.1:8099/cold/vault/shamir/unlock-share \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"custodianId": "合伙人A", "share": "SSS1-2-3-1-..."}'

# 3. 第 2 位保管人提交自己的分片（凑够 2 份，瞬间返回 unlocked: true，保险箱解锁成功！）
curl -X POST http://127.0.0.1:8099/cold/vault/shamir/unlock-share \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"custodianId": "合伙人C", "share": "SSS1-2-3-3-..."}'
```

---

### 5.3 模式一（`POLICY_QUORUM`）审批员注册与提现审批接口

```bash
# 1. 注册风控审批员（如果不传公钥 ed25519PubKeyHex，冷钱包会贴心帮他生成一对，私钥 privateKeyHexOnce 只展示这一次给审批员自己存好，冷钱包只留公钥！）
curl -X POST http://127.0.0.1:8099/cold/multisig/approvers \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"approverId": "risk-officer-1"}'

# 2. 查看当前等待多人签字放行的提现/归集提案列表
curl -s "http://127.0.0.1:8099/cold/multisig/proposals?status=PENDING_QUORUM" | jq .

# 3. 审批员对待签消息 "WALLET_CENTRAL_QUORUM_V1:{chainType}:{fromAddress小写}:{proposalId}" 做 Ed25519 签名后提交同意：
curl -X POST "http://127.0.0.1:8099/cold/multisig/proposals/${PROPOSAL_ID}/approve" \
  -H "Content-Type: application/json" \
  -d '{
    "approverId": "risk-officer-1",
    "signatureHex": "审批员算出的128位十六进制Ed25519签名"
  }'
# 一旦凑够 M 个审批员签名，提案状态变为 APPROVED_READY，热钱包下一个轮询周期（几秒内）就会自动拿走签名并打款上链！

# 4. 如果发现是异常提现，风控官可直接驳回该提案：
curl -X POST "http://127.0.0.1:8099/cold/multisig/proposals/${PROPOSAL_ID}/reject" \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"approverId": "risk-officer-1", "reason": "疑似异常地址，拒绝出金"}'
```

---

### 5.4 模式二（`ONCHAIN_MULTISIG`）查询链上多签地址与权限配置

开启链上原生多签前，你需要知道多签地址是多少、比特币赎回脚本是什么、或者波场账户权限该怎么改，调这个接口直接一键导出：

```bash
# 查询波场 TRX 链上多签主地址及可直接提交给波场节点的 AccountPermissionUpdate 权限配置 JSON
curl -s "http://127.0.0.1:8099/cold/multisig/onchain/account?chainType=TRX" | jq .

# 查询比特币 BTC 链上 3 开头的 P2SH 多签地址与 BIP-67 赎回脚本 (redeemScriptHex)
curl -s "http://127.0.0.1:8099/cold/multisig/onchain/account?chainType=BTC" | jq .

# 同样支持 ETH / BNB / SUI / APT / XRP 等公链
curl -s "http://127.0.0.1:8099/cold/multisig/onchain/account?chainType=SUI" | jq .
```

---

### 5.5 模式三（`TSS_MPC`）分片健康监控与管理接口

> 在 `TSS_MPC` 模式下，哪怕你原本已经在用普通热钱包地址了，切换到 `TSS_MPC` 后第一次签名时，系统也会自动把该账户升级拆分为 `N` 个独立加密分片文件（`~/.wallet-central/cold-vault/mpc-shards/mpc-shard-{1..N}.v3.json`），无需迁移链上资金！

```bash
# 1. 查看所有 MPC 分片在线状态、是否满足门限仲裁以及已纳管的 MPC 账户列表
curl -s http://127.0.0.1:8099/cold/multisig/mpc/status | jq .

# 2. 纯随机无单点新建一个全新的 MPC 门限账户（可选）
curl -X POST http://127.0.0.1:8099/cold/multisig/mpc/keygen \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"chainType": "ETH"}'

# 3. 维护或演练时将某个分片节点置为离线/上线（例如 2-of-3 模式下关掉 3 号分片，依然能靠 1、2 号正常出金）
curl -X POST http://127.0.0.1:8099/cold/multisig/mpc/shard-state \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: 你的管理员令牌" \
  -d '{"shardIndex": 3, "online": false}'
```

---

## 6. 接口五：运营管理后台（`wallet-central-admin`）常用接口速查

管理后台后端（`wallet-central-admin`）默认监听 `http://127.0.0.1:8080`，配合前端网页 `wallet-central-admin-vue` 使用。如果你也想通过 API 调用后台功能，所有请求只需在 Header 带上登录拿到的 `Authorization: Bearer <token>`：

| 功能模块 | 接口路径 | 常用操作大白话说明 |
| --- | --- | --- |
| **币种与代币合约** | `GET / POST / PUT /wallet/coin` | **最常用**：比如你要新支持 `USDT-TRC20`，在这里新增一条 `chainType=TRX`、`type=token`、`address=TR7NHqje...`、`coinDecimals=6`、`minCollectAmount=10`，热钱包立刻开始认这个币！ |
| **充值地址池** | `GET /wallet/address/list` | 按公链筛选查看已经分配出去的所有充值地址与 HD 路径编号。 |
| **分户余额账本** | `GET /wallet/account/list` | 查看当前哪些用户的充值地址里还有没归集走的余额，支持一键导出 Excel 对账表。 |
| **充值入账记录** | `GET /wallet/deposit/list` | 查每一笔链上充值的交易哈希、金额、区块高度以及有没有被归集走。 |
| **提现状态监控** | `GET / PUT /wallet/withdraw` | 查看提现单走到哪一步了（`0` 待处理 ➔ `1` 上链中 ➔ `2` 已上链 ➔ `3` 已通知上游 ➔ `6` 热钱包余额不足）；可把卡住的异常单改为 `4` 触发撤销退钱。 |
| **自动归集记录** | `GET /wallet/collect/list` | 查看系统自动把零散充值地址里的钱汇总到冷钱包归集地址的每一笔交易哈希。 |
| **手续费垫付记录** | `GET /wallet/transfer/list` | 查看热钱包为了归集代币（如 USDT），自动给哪几个充值地址打过多少 `ETH` 或 `TRX` 当路费。 |
| **账户账变流水** | `GET /wallet/transaction/list` | 每一笔“充值加钱”和“归集扣钱”的会计明细流水，确保一分钱都不差。 |
| **回调通知重推** | `GET / PUT /wallet/notify` | 如果你的业务服务器刚才重启导致没收到充值回调，可以在这里把通知状态改回 `0`，钱包马上重新推给你！ |
| **多签治理代理** | `/wallet/multisig/*` | 后台内置的冷钱包多签治理代理接口（`/config`、`/proposals`、`/proposals/{id}/approve`、`/onchain/account`、`/mpc/status`）。 |
