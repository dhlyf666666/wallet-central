# 部署与运维配置指南

本文档面向系统架构师、DevOps 与安全运维工程师，提供 **Wallet Central** 多链冷热钱包集群及可视化运营中台的标准化部署流程、密钥初始化步骤、多链节点配置清单及常见运维排障指南。

---

## 0. 部署拓扑与组件职责

系统由三大组件构成，采用**冷热分离 + 单链单进程隔离**架构。生产部署时**无需启动全部 18 条公链模块，仅需按实际业务开通的公链按需部署对应热钱包实例**：

1. **冷钱包服务 `wallet-cold`（核心必选，单实例/主备内网隔离部署，默认端口 `8099`）**
   - 统一负责 18 条公链的 HD 充值地址派生、Keystore V3 密钥库管理、离线交易签名以及三模式多签/门限策略执行。
   - **网络安全基线**：部署于无公网出站路由的内网安全隔离区（Subnet B），防火墙仅放行已授权热钱包与管理中台的内网 IP 访问 `8099` 端口。
2. **公链热钱包集群 `wallet-{chain}`（按需部署，每条公链独立进程）**
   - 例如业务仅开通 Ethereum 与 TRON 时，仅需部署 `wallet-eth`（`8091`）与 `wallet-tron`（`8093`）。
   - 热钱包节点**不存储任何私钥**，仅负责区块链区块扫描、充值入账清结算、自动 Gas 补给与归集调度、以及已签名原始交易的链上广播。
3. **可视化运营与审计中台（推荐部署）**
   - 管理中台后端 **[`wallet-central-admin`](https://github.com/dhlyf666666/wallet-central-admin)**（默认端口 `8080`）与前端控制台 **[`wallet-central-admin-vue`](https://github.com/dhlyf666666/wallet-central-admin-vue)**，接入企业内网 VPN 或堡垒机访问。

---

## 1. 基础环境与中间件准备

- **运行时与构建工具**：`wallet-central` 需 **JDK 21 LTS**（`wallet-central-admin` 支持 JDK 17 / JDK 8）及 **Maven 3.8+**
- **MySQL 8.0+**：持久化核心账务表、充提归集流水与公开地址元数据（100% 零私钥）
- **Redis 6.2+**：提供托管地址池高速匹配缓存与 Redisson 分布式锁
- **Apache Kafka 3.x**：承载 `block_number → tx → deposit` 三级异步削峰流水线

### 快速拉起基础中间件（Docker 参考命令）

若目标环境尚未部署现成中间件集群，可通过容器快速初始化单机环境：

```bash
# 1. 启动 MySQL 8.0
docker run -d --name wallet-mysql -p 3306:3306 \
  -e MYSQL_ROOT_PASSWORD=ChangeMe_DbPass_2026 \
  -e MYSQL_DATABASE=manage \
  mysql:8.0 --character-set-server=utf8mb4 --collation-server=utf8mb4_general_ci

# 2. 启动 Redis 7
docker run -d --name wallet-redis -p 6379:6379 redis:7-alpine

# 3. 启动 KRaft 模式 Kafka（免 ZooKeeper）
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

---

## 2. 数据库 Schema 初始化

核心引擎与管理中台共享 `manage` 数据库，请按以下顺序导入初始化脚本：

```bash
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"

# 1. 导入管理中台 RBAC 权限表、定时任务表及 18 链数据字典（来自 wallet-central-admin）
mysql -h 127.0.0.1 -u root -p manage < wallet-central-admin/sql/ry_20240629.sql
mysql -h 127.0.0.1 -u root -p manage < wallet-central-admin/sql/quartz.sql
mysql -h 127.0.0.1 -u root -p manage < wallet-central-admin/sql/wallet_menu_dict.sql

# 2. 导入钱包核心清结算账务表与 18 条主链基础币种数据（来自 wallet-central）
mysql -h 127.0.0.1 -u root -p manage < wallet-central/manage_init.sql
```

---

## 3. 生成双向非对称通信密钥与安全凭证

热钱包与冷钱包之间的离线签名请求采用**双层 RSA-2048 信封加密 + 时间窗一次性 Nonce 防重放认证**。可执行以下标准化脚本一次性生成全套通信密钥对与管理凭证（文件权限自动锁定为 `0600`）：

```bash
mkdir -p ~/.wallet-central && chmod 700 ~/.wallet-central
TMP_KEY_DIR=$(mktemp -d)

openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TMP_KEY_DIR/hot_priv.pem" 2>/dev/null
openssl rsa -in "$TMP_KEY_DIR/hot_priv.pem" -pubout -out "$TMP_KEY_DIR/hot_pub.pem" 2>/dev/null
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TMP_KEY_DIR/cold_priv.pem" 2>/dev/null
openssl rsa -in "$TMP_KEY_DIR/cold_priv.pem" -pubout -out "$TMP_KEY_DIR/cold_pub.pem" 2>/dev/null

cat > ~/.wallet-central/wallet-secrets.env <<EOF
# 数据库访问口令
export WALLET_DB_PASSWORD="ChangeMe_DbPass_2026"

# 冷热钱包双向 RSA-2048 传输密钥（跨主机部署时：热钱包仅分发 HOT_PRIVATE + COOL_PUBLIC，冷钱包仅分发 COOL_PRIVATE + HOT_PUBLIC）
export WALLET_HOT_RSA_PRIVATE_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/hot_priv.pem" | tr -d '\n')"
export WALLET_HOT_RSA_PUBLIC_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/hot_pub.pem" | tr -d '\n')"
export WALLET_COOL_RSA_PRIVATE_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/cold_priv.pem" | tr -d '\n')"
export WALLET_COOL_RSA_PUBLIC_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/cold_pub.pem" | tr -d '\n')"
export WALLET_TRANSPORT_SIGN_KEY="$(openssl rand -hex 24)"

# 冷钱包高危管理接口鉴权令牌 (X-Cold-Admin-Token)
export COLD_ADMIN_TOKEN="$(openssl rand -hex 24)"

# 上下游业务 Webhook HMAC-SHA256 签名共享密钥
export WALLET_HOOK_SECRET="$(openssl rand -hex 24)"

# 管理中台 JWT 令牌签名密钥
export WALLET_ADMIN_JWT_SECRET="$(openssl rand -hex 32)"
EOF

chmod 600 ~/.wallet-central/wallet-secrets.env
rm -rf "$TMP_KEY_DIR"
echo "安全凭证已生成至 ~/.wallet-central/wallet-secrets.env"
```

---

## 4. 编译与冷钱包服务部署

### 4.1 全量编译打包

```bash
cd wallet-central
mvn clean install -DskipTests
```

### 4.2 启动冷钱包服务 `wallet-cold`

> **生产安全要求**：生产环境必须设置 `export COLD_SANDBOX_ENABLED=false` 以彻底关闭本地沙箱模拟接口（`/mock-evm-rpc` 与 `/mock-finance`），且不建议将主口令写入环境变量文件。

```bash
source ~/.wallet-central/wallet-secrets.env
export COLD_SANDBOX_ENABLED=false

nohup java -jar wallet-cold/target/cold-wallet.jar > cold.log 2>&1 &
```

### 4.3 初始化 Keystore V3 密钥库并导出各链热钱包公开地址

首次部署时调用 `/cold/vault/init` 完成主种子初始化与加密落盘，并获取全部 18 条公链的热钱包公开出金地址：

```bash
source ~/.wallet-central/wallet-secrets.env

# 1. 初始化 Keystore V3 密钥库（支持可选传入 "mnemonic" 导入离线备份的 BIP-39 助记词）
curl -X POST http://127.0.0.1:8099/cold/vault/init \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"passphrase": "REPLACE_WITH_HIGH_ENTROPY_MASTER_PASSPHRASE"}'

# 2. 查询各公链热钱包公开出金地址（用于配置热钱包环境变量及注入链上备付金）
curl -s http://127.0.0.1:8099/cold/address/hot-wallets | jq .
```

> **重启后解锁机制**：冷钱包进程重启后自动处于 `SEALED` 密封锁定态，运维人员需调用一次 `POST /cold/vault/unlock`（或通过 Shamir 门限分片接口 `POST /cold/vault/shamir/unlock-share` 多人协同解锁）将其解封至内存方可恢复签名服务。

---

## 5. 公链热钱包节点按需部署

启动任意公链热钱包实例仅需指定 4 类核心参数：
1. **区块链 RPC 节点地址**（自建全节点或企业级节点服务如 Alchemy / QuickNode / TronGrid）；
2. **冷钱包内网地址**（`cool.wallet.url`）；
3. **当前公链的热钱包公开出金地址**（`*_HOT_WALLET_ADDRESS`）；
4. **冷钱包资金归集目标地址**（`wallet.collectAddress`，用于接收各充值分户自动归集的沉淀资金）。

### 部署示例：启动 Ethereum 热钱包（`wallet-eth`）

```bash
source ~/.wallet-central/wallet-secrets.env
export ETH_HOT_WALLET_ADDRESS="0xYourDerivedEthHotWalletPublicAddress"

nohup java -jar wallet-eth/target/eth-wallet.jar \
  --eth.rpcAddress="https://eth-mainnet.g.alchemy.com/v2/YOUR_API_KEY" \
  --cool.wallet.url="http://127.0.0.1:8099" \
  --wallet.collectAddress="0xYourColdWalletCollectionAddress" \
  --wallet.confirm-blocks=12 \
  --wallet.hook.base-url="http://internal-biz-gateway:9000" \
  > eth.log 2>&1 &
```

### 18 条公链热钱包模块配置核对表

| 公链 | 部署模块 | 默认端口 | 核心 RPC 与公开热钱包地址配置项 | 生产建议确认块数 |
| --- | --- | :---: | --- | :---: |
| **Ethereum** | `wallet-eth` | `8091` | `eth.rpcAddress` · `ETH_HOT_WALLET_ADDRESS` (`cold.eth.chain-id=1`) | `12` ~ `32` |
| **BNB Chain** | `wallet-bsc` | `8092` | `eth.rpcAddress` · `BNB_HOT_WALLET_ADDRESS` (`cold.bsc.chain-id=56`) | `15` |
| **TRON** | `wallet-tron` | `8093` | `tronnode.grpc.endpoint` · `tron.trongrid.url` · `TRX_HOT_WALLET_ADDRESS` | `19` |
| **Bitcoin** | `wallet-btc` | `8094` | `btc.rcp.address` · `BTC_HOT_WALLET_ADDRESS` | `3` ~ `6` |
| **Solana** | `wallet-sol` | `8106` | `sol.rpcAddress` · `SOL_HOT_WALLET_ADDRESS` | `32` (`confirmed`) |
| **Sui** | `wallet-sui` | `8107` | `sui.rpcAddress` · `SUI_HOT_WALLET_ADDRESS` | `5` |
| **Aptos** | `wallet-apt` | `8108` | `apt.rpcAddress` · `APT_HOT_WALLET_ADDRESS` | `5` |
| **TON** | `wallet-ton` | `8109` | `ton.rpcAddress` · `ton.apiKey` · `TON_HOT_WALLET_ADDRESS` | `3` |
| **XRP Ledger** | `wallet-xrp` | `8110` | `xrp.rpcAddress` · `XRP_HOT_WALLET_ADDRESS` | `2` (`validated`) |
| **Polygon** | `wallet-polygon` | `8101` | `evm.wallet.rpc-address` · `POLYGON_HOT_WALLET_ADDRESS` | `64` ~ `128` |
| **Arbitrum** | `wallet-arb` | `8102` | `evm.wallet.rpc-address` · `ARB_HOT_WALLET_ADDRESS` | `15` |
| **Optimism** | `wallet-op` | `8103` | `evm.wallet.rpc-address` · `OP_HOT_WALLET_ADDRESS` | `15` |
| **Base** | `wallet-base` | `8104` | `evm.wallet.rpc-address` · `BASE_HOT_WALLET_ADDRESS` | `15` |
| **Avalanche** | `wallet-avax` | `8105` | `evm.wallet.rpc-address` · `AVAX_HOT_WALLET_ADDRESS` | `12` |
| **Litecoin** | `wallet-ltc` | `8111` | `ltc.rpcAddress` · `ltc.rpcUser` · `ltc.rpcPassword` · `LTC_HOT_WALLET_ADDRESS` | `6` ~ `12` |
| **Dogecoin** | `wallet-doge` | `8112` | `doge.rpcAddress` · `doge.rpcUser` · `doge.rpcPassword` · `DOGE_HOT_WALLET_ADDRESS` | `20` ~ `40` |
| **Filecoin** | `wallet-fil` | `8095` | `fil.rpcAddress` · `FIL_HOT_WALLET_ADDRESS` | `30` |
| **Aleo** | `wallet-aleo` | `8096` | `aleo.rpcHttpUrl` · `ALEO_HOT_WALLET_ADDRESS` | `10` |

---

## 6. 管理中台后端与前端控制台部署

### 6.1 启动管理中台后端 `wallet-central-admin`（默认 `8080` 端口）

```bash
cd wallet-central-admin
source ~/.wallet-central/wallet-secrets.env

mvn clean package -DskipTests
nohup java -jar ruoyi-admin/target/ruoyi-admin.jar \
  --spring.datasource.druid.master.password="${WALLET_DB_PASSWORD}" \
  --token.secret="${WALLET_ADMIN_JWT_SECRET}" \
  --wallet.cold.url="http://127.0.0.1:8099" \
  --wallet.cold.admin-token="${COLD_ADMIN_TOKEN}" \
  > admin.log 2>&1 &
```

### 6.2 构建前端静态资源并配置 Nginx 反向代理

```bash
cd wallet-central-admin-vue
npm install --legacy-peer-deps
npm run build:prod
```

Nginx 生产站点参考配置：

```nginx
server {
    listen       80;
    server_name  wallet-console.internal.example.com;

    root   /var/www/wallet-central-admin-vue/dist;
    index  index.html;

    location / {
        try_files $uri $uri/ /index.html;
    }

    location /prod-api/ {
        proxy_set_header Host $http_host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_pass http://127.0.0.1:8080/;
    }
}
```
> 初始管理员账户为 `admin` / `admin123`，首次登录后请立即修改默认口令并按需划分财务、风控与运维 RBAC 角色。

---

## 7. 多签与门限托管策略配置参考

在 `wallet-cold` 的 `application.properties` 或启动参数中可按需启用单一模式或跨链异构组合策略：

### 方案一：离线风控策略仲裁多签（全 18 链通用，零额外链上 Gas）
```properties
cold.multisig.mode=POLICY_QUORUM
cold.multisig.threshold=2
cold.multisig.total-signers=3
```

### 方案二：链上原生协议 / 智能合约多签（波场权限多签、比特币 BIP-67 P2SH、以太坊 Safe 等）
```properties
cold.multisig.threshold=2
cold.multisig.total-signers=3
cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
cold.multisig.chain-modes.ETH=ONCHAIN_MULTISIG
```

### 方案三：`(t, n)` MPC 门限密码学签名（无完整私钥重构，零额外链上 Gas）
```properties
cold.multisig.mode=TSS_MPC
cold.multisig.threshold=2
cold.multisig.total-signers=3
```

---

## 8. 常见运维排障指南（FAQ）

1. **如何在无外部区块链节点的本地开发环境中验证完整充提闭环？**
   - 本地就绪 MySQL、Redis 与 Kafka 后，在 `wallet-central` 根目录依次执行 `./start-closed-loop.sh` 与 `./verify-closed-loop.sh`。系统将自动启用冷钱包内置的本地模拟 EVM JSON-RPC 节点与上游 Webhook 验签沙箱完成全链路自动化回归验证。
2. **冷钱包重启后，热钱包请求签名返回 `Cold wallet vault is SEALED / LOCKED`？**
   - 属预期安全机制。生产模式下冷钱包不持久化明文口令，重启后默认进入 `SEALED` 密封态。请调用 `POST /cold/vault/unlock` 或通过 Shamir 多保管人分片接口完成内存解锁。
3. **链上合约代币（如 USDT-ERC20 / USDT-TRC20）转入后未触发入账？**
   - 请在运营控制台 **【币种配置】** 模块确认已登记该代币合约地址（`type = token`，合约地址大小写/格式准确，且 `coin_decimals` 精度与链上合约一致，例如波场 USDT 为 `6`）。
4. **代币充值分户缺乏原生主链币（ETH / TRX）时如何完成资金归集？**
   - 请确保对应公链的**热钱包出金地址**持有充足的原生主链币备付金。归集调度器检测到代币余额达标但原生 Gas 不足时，会自动由热钱包发起精准 Gas 补给交易（记录于 `fee_transfer` 表），待下一调度周期手续费确认后自动执行代币全额归集。
