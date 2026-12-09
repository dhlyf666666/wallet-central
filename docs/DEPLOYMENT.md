# 生产环境部署与安全加固指南

本文档面向运维与安全工程师，提供 **Wallet Central** 全栈组件的生产环境部署步骤、密钥生成流程与多链配置清单。

---

## 1. 推荐网络拓扑

```text
[公网 / 区块链网络]
       ▲
       │ JSON-RPC / gRPC (仅出站)
[业务内网热区 Subnet A]
  ├── wallet-eth / wallet-bsc / wallet-tron / wallet-btc / wallet-fil
  ├── wallet-central-admin + wallet-central-admin-vue (接入内网 VPN / 堡垒机)
  └── MySQL 8.0 / Redis 7.0 / Kafka 集群
       │
       │ 仅放行热钱包 IP 访问 8099 端口 /sign/*
       ▼
[签名隔离区 Subnet B]
  └── wallet-cold (禁公网出站，内存驻留主密钥)
```

---

## 2. 生成生产级通信密钥对

严禁在生产环境使用代码库内置的联调密钥。部署前请通过 `openssl` 生成两对独立的 2048-bit RSA 密钥对（分别代表热钱包身份密钥 `REQUEST_*` 与冷钱包加密密钥 `COOL_*`）：

```bash
# 1. 生成热钱包请求签名密钥对
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out request_priv.pem
openssl rsa -in request_priv.pem -pubout -out request_pub.pem

# 2. 生成冷钱包传输加密密钥对
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out cool_priv.pem
openssl rsa -in cool_priv.pem -pubout -out cool_pub.pem

# 3. 提取单行 Base64 字符串用于写入 application.properties
grep -v '^-----' request_priv.pem | tr -d '\n'; echo
grep -v '^-----' request_pub.pem  | tr -d '\n'; echo
grep -v '^-----' cool_priv.pem    | tr -d '\n'; echo
grep -v '^-----' cool_pub.pem     | tr -d '\n'; echo
```

密钥分发原则：
- **各热钱包节点**：仅配置 `REQUEST_PRIVATE_KEY` + `COOL_PUBLIC_KEY` + `REQUEST_MD5_SIGN_KEY`。
- **冷钱包节点（`wallet-cold`）**：仅配置 `COOL_PRIVATE_KEY` + `REQUEST_PUBLIC_KEY` + `REQUEST_MD5_SIGN_KEY`。

---

## 3. 数据库完整初始化顺序

将核心引擎与管理后台部署在同一 `manage` 数据库时，按以下顺序执行 SQL 脚本：

```bash
# 1. 创建数据库
mysql -u root -p -e "CREATE DATABASE manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"

# 2. 导入管理后台基础权限表与 Quartz 调度表（来自 wallet-central-admin 仓库）
mysql -u root -p manage < wallet-central-admin/sql/ry_20240629.sql
mysql -u root -p manage < wallet-central-admin/sql/quartz.sql
mysql -u root -p manage < wallet-central-admin/sql/wallet_menu_dict.sql

# 3. 导入钱包核心账务表与主链币种种子数据（来自 wallet-central 仓库）
mysql -u root -p manage < wallet-central/manage_init.sql
```

---

## 4. 冷库 Keystore V3 初始化、口令解锁与 HD 地址派生

1. **生产环境默认 SEALED 密封启动（零明文主种子落盘）**：
   - `wallet-cold` 启动时若未设置 `COLD_VAULT_PASSPHRASE`，默认处于 **`SEALED`（锁定态）**。
   - 首次部署时，由管理员携带 `X-Cold-Admin-Token` 调用 `/cold/vault/init` 初始化 Keystore V3（支持传入离线备份的 BIP-39 助记词，或由冷库 CSPRNG 生成 512-bit 主种子）：
   ```bash
   curl -X POST http://127.0.0.1:8099/cold/vault/init \
     -H "Content-Type: application/json" \
     -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
     -d '{"passphrase": "YOUR_HIGH_ENTROPY_PASSPHRASE_AT_LEAST_12_CHARS"}'
   ```
   - 冷库重启后调用 `/cold/vault/unlock` 解锁至易失内存，紧急风控时调用 `/cold/vault/lock` 立即擦除内存主种子：
   ```bash
   curl -X POST http://127.0.0.1:8099/cold/vault/unlock \
     -H "Content-Type: application/json" \
     -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
     -d '{"passphrase": "YOUR_HIGH_ENTROPY_PASSPHRASE_AT_LEAST_12_CHARS"}'
   ```

2. **获取各链热钱包公开地址与批量预派生用户充值地址**：
   ```bash
   # 查询冷库按 m/44'/{coinType}'/1'/... 派生出的 18 条链热钱包公开地址（配置到各热钱包环境变量）
   curl -s http://127.0.0.1:8099/cold/address/hot-wallets | jq .

   # 按 BIP-44 / SLIP-0010 批量预派生 50 个 ETH 充值地址（数据库仅保存公开地址、hd_path 与公钥指纹）
   curl -X POST http://127.0.0.1:8099/cold/address/generate \
     -H "Content-Type: application/json" \
     -d '{"chainType": "ETH", "count": 50}'
   ```

3. **配置三模式多签与 Shamir M-of-N 金库协同解锁（可选）**：
   - **配置全局或按公链多签模式**（支持 `SINGLE` / `POLICY_QUORUM` / `ONCHAIN_MULTISIG` / `TSS_MPC` 混合配置）：
   ```properties
   cold.multisig.mode=POLICY_QUORUM
   cold.multisig.threshold=2
   cold.multisig.total-signers=3
   cold.multisig.chain-modes.ETH=TSS_MPC
   cold.multisig.chain-modes.SOL=TSS_MPC
   cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
   cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
   ```
   - **GF($2^8$) Shamir 分片初始化与 M-of-N 协同解锁**：
   ```bash
   # 将金库主口令拆分为 2-of-3 Shamir 分片并立即进入锁定态
   curl -X POST http://127.0.0.1:8099/cold/vault/shamir/split \
     -H "Content-Type: application/json" -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
     -d '{"threshold": 2, "totalShares": 3, "initializeVault": true, "lockImmediately": true}'

   # 由任意 2 名保管人分别提交各自持有的 SSS1-... 分片即可协同解锁金库
   curl -X POST http://127.0.0.1:8099/cold/vault/shamir/unlock-share \
     -H "Content-Type: application/json" -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
     -d '{"custodianId": "cfo", "share": "SSS1-2-3-1-..."}'
   ```
   - **链上多签账户查询（`ONCHAIN_MULTISIG`）与策略审批（`POLICY_QUORUM`）**：
   ```bash
   # 查询 BTC P2SH 赎回脚本 / TRON 权限多签配置 JSON / Safe 多签地址
   curl -s "http://127.0.0.1:8099/cold/multisig/onchain/account?chainType=BTC" | jq .

   # 查看待审批多签提案并提交审批员离线 Ed25519 数字签名
   curl -s "http://127.0.0.1:8099/cold/multisig/proposals?status=PENDING_QUORUM" | jq .
   curl -X POST "http://127.0.0.1:8099/cold/multisig/proposals/${PROPOSAL_ID}/approve" \
     -H "Content-Type: application/json" \
     -d '{"approverId": "risk-officer-1", "signatureHex": "..."}'
   ```

---

## 5. 各公链关键配置核对表（热钱包节点 100% 零私钥）

所有 `wallet-<chain>` 热钱包模块**仅需配置公开的热钱包出金地址（`*_HOT_WALLET_ADDRESS`）**，无需也严禁配置任何区块链私钥：

| 公链模块 | 默认端口 | 关键 RPC 与公开地址参数 | 建议确认块数 (`wallet.confirm-blocks`) |
| --- | --- | --- | --- |
| `wallet-eth` | `8091` | `eth.rpcAddress`、`cold.eth.chain-id=1`、`ETH_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `12` ~ `32` |
| `wallet-bsc` | `8092` | `eth.rpcAddress`、`cold.bsc.chain-id=56`、`BNB_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `15` |
| `wallet-polygon` | `8101` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=137`、`POLYGON_HOT_WALLET_ADDRESS` | `64` ~ `128` |
| `wallet-arb` | `8102` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=42161`、`ARB_HOT_WALLET_ADDRESS` | `12` ~ `20` |
| `wallet-op` | `8103` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=10`、`OP_HOT_WALLET_ADDRESS` | `12` ~ `20` |
| `wallet-base` | `8104` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=8453`、`BASE_HOT_WALLET_ADDRESS` | `12` ~ `20` |
| `wallet-avax` | `8105` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=43114`、`AVAX_HOT_WALLET_ADDRESS` | `12` |
| `wallet-sol` | `8106` | `sol.rpcAddress`、`SOL_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `32` (`confirmed`) |
| `wallet-sui` | `8107` | `sui.rpcAddress`、`SUI_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `5` |
| `wallet-apt` | `8108` | `apt.rpcAddress` (REST `/v1`)、`APT_HOT_WALLET_ADDRESS` | `2` ~ `5` |
| `wallet-ton` | `8109` | `ton.rpcAddress`、`ton.apiKey`、`TON_HOT_WALLET_ADDRESS` | `3` |
| `wallet-tron` | `8093` | `tronnode.grpc.endpoint`、`tron.trongrid.url`、`TRX_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `19` |
| `wallet-xrp` | `8110` | `xrp.rpcAddress`、`XRP_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `1` ~ `2` (`validated`) |
| `wallet-btc` | `8094` | `btc.rcp.address`、`btc.wallet.path`、`BTC_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `3` ~ `6` |
| `wallet-ltc` | `8111` | `ltc.rpcAddress`、`ltc.rpcUser`、`ltc.rpcPassword`、`LTC_HOT_WALLET_ADDRESS` | `6` ~ `12` |
| `wallet-doge` | `8112` | `doge.rpcAddress`、`doge.rpcUser`、`doge.rpcPassword`、`DOGE_HOT_WALLET_ADDRESS` | `20` ~ `40` |
| `wallet-fil` | `8095` | `fil.rpcAddress`、`FIL_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `30` |
| `wallet-aleo` | `8096` | `aleo.rpcHttpUrl`、`aleo.rpcHttpUrl.broadcast`、`ALEO_HOT_WALLET_ADDRESS`、`wallet.collectAddress` | `10` |
