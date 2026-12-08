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

## 4. 冷钱包内存主密钥解锁与地址池预生成

1. **不在磁盘保存主密钥**：在生产 `wallet-cold` 配置中将 `cold.master-secret` 置空，启动进程后由运维管理员通过安全终端向内网接口注入内存主密钥：
   ```bash
   curl -X POST http://127.0.0.1:8099/cold/vault/unlock \
     -H "Content-Type: application/json" \
     -d '{"masterSecret": "YOUR_HIGH_ENTROPY_PASSPHRASE"}'
   ```
   > **注意**：`wallet-cold` 重启后需使用**同一主密钥**重新解锁，否则历史已生成的 `AES:...` 地址私钥将无法解密签名。

2. **批量预生成或实时分配充值地址**：
   ```bash
   # 批量预生成 50 个 ETH 充值地址（私钥加密入库，接口仅返回公开地址）
   curl -X POST http://127.0.0.1:8099/cold/address/generate \
     -H "Content-Type: application/json" \
     -d '{"chainType": "ETH", "count": 50}'
   ```
   热钱包在每次扫块周期会自动增量同步新增地址至 Redis 缓存，无需重启热钱包进程。

---

## 5. 各公链关键配置核对表

启动任意 `wallet-<chain>` 模块前，请核对以下参数已指向真实私有节点与正式地址：

| 公链模块 | 默认端口 | 关键 RPC 与链参数 | 建议确认块数 (`wallet.confirm-blocks`) |
| --- | --- | --- | --- |
| `wallet-eth` | `8091` | `eth.rpcAddress`、`cold.eth.chain-id=1`、`eth.walletAddress`、`wallet.collectAddress` | `12` ~ `32` |
| `wallet-bsc` | `8092` | `eth.rpcAddress`、`cold.bsc.chain-id=56`、`eth.walletAddress`、`wallet.collectAddress` | `15` |
| `wallet-polygon` | `8101` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=137`、`evm.wallet.hot-wallet-address` | `64` ~ `128` |
| `wallet-arb` | `8102` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=42161`、`evm.wallet.hot-wallet-address` | `12` ~ `20` |
| `wallet-op` | `8103` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=10`、`evm.wallet.hot-wallet-address` | `12` ~ `20` |
| `wallet-base` | `8104` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=8453`、`evm.wallet.hot-wallet-address` | `12` ~ `20` |
| `wallet-avax` | `8105` | `evm.wallet.rpc-address`、`evm.wallet.chain-id=43114`、`evm.wallet.hot-wallet-address` | `12` |
| `wallet-sol` | `8106` | `sol.rpcAddress`、`sol.hotWalletAddress`、`sol.hotWalletPrivateKey`、`wallet.collectAddress` | `32` (`confirmed`) |
| `wallet-sui` | `8107` | `sui.rpcAddress`、`sui.hotWalletAddress`、`sui.hotWalletPrivateKey`、`wallet.collectAddress` | `5` |
| `wallet-apt` | `8108` | `apt.rpcAddress` (REST `/v1`)、`apt.hotWalletAddress`、`apt.hotWalletPrivateKey` | `2` ~ `5` |
| `wallet-ton` | `8109` | `ton.rpcAddress`、`ton.apiKey`、`ton.hotWalletAddress`、`ton.hotWalletPrivateKey` | `3` |
| `wallet-tron` | `8093` | `tronnode.grpc.endpoint`、`tron.trongrid.url`、`hot.wallet.address`、`wallet.collectAddress` | `19` |
| `wallet-xrp` | `8110` | `xrp.rpcAddress`、`xrp.hotWalletAddress`、`xrp.hotWalletPrivateKey`、`wallet.collectAddress` | `1` ~ `2` (`validated`) |
| `wallet-btc` | `8094` | `btc.rcp.address`、`btc.wallet.path`、`hot.wallet.address`、`wallet.collectAddress` | `3` ~ `6` |
| `wallet-ltc` | `8111` | `ltc.rpcAddress`、`ltc.rpcUser`、`ltc.rpcPassword`、`ltc.hotWalletAddress` | `6` ~ `12` |
| `wallet-doge` | `8112` | `doge.rpcAddress`、`doge.rpcUser`、`doge.rpcPassword`、`doge.hotWalletAddress` | `20` ~ `40` |
| `wallet-fil` | `8095` | `fil.rpcAddress`、`hot.wallet.address`、`wallet.collectAddress` | `30` |
| `wallet-aleo` | `8096` | `aleo.rpcHttpUrl`、`aleo.rpcHttpUrl.broadcast`、`hot.wallet.address`、`wallet.collectAddress` | `10` |

> **热钱包出金私钥保护建议**：所有热钱包配置文件中的热钱包私钥字段（如 `evm.wallet.hot-wallet-private-key`、`sol.hotWalletPrivateKey`、`eth.walletPrivateKey`）均支持直接填写经 `ColdKeyVault` 加密后的 `AES:...` 密文字符串，从而实现热钱包宿主机磁盘**零明文私钥**部署。
