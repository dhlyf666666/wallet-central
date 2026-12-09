# 手把手部署手册（从零跑通到生产上线）

这份文档不讲虚词，用**最直白的步骤 + 可直接复制粘贴的命令**，带你从一台空服务器把 **Wallet Central** 全套系统稳稳跑起来。

---

## 0. 部署前先搞懂：一共要启动哪几个程序？

整套系统分为 3 个代码仓库，**你不需要把 18 条公链全部启动，你的业务用哪几条链，就只启动哪几个程序**：

1. **冷钱包 `wallet-cold`（必装，只起 1 个，默认端口 `8099`）**
   - 它是整套系统的“加密保险箱”。所有公链生成充值地址、给提现交易盖章签名都找它。
   - **安全关键**：生产环境把它放在不对外网开放的内网机器上，只允许你的热钱包机器访问它的 `8099` 端口。
2. **热钱包 `wallet-xxx`（按需启动，每条链 1 个独立程序）**
   - 比如你目前只做 **以太坊 (`wallet-eth`，端口 `8091`)** 和 **波场 (`wallet-tron`，端口 `8093`)**，那就只启动这两个 jar 包即可！以后想开 Solana 再随时加启 `wallet-sol`。
   - 热钱包机器上**没有任何私钥**，只负责盯区块链有没有人充钱、以及把冷钱包签好名的提现交易广播出去。
3. **可视化运营后台（推荐安装，方便查账、配代币合约、重推通知）**
   - 后端 **[`wallet-central-admin`](https://github.com/dhlyf666666/wallet-central-admin)**（端口 `8080`）+ 前端网页 **[`wallet-central-admin-vue`](https://github.com/dhlyf666666/wallet-central-admin-vue)**。

---

## 1. 准备基础软件环境

你需要准备以下 4 样常见基础软件：
- **Java 环境**：`wallet-central` 需要 **JDK 21**（`wallet-central-admin` 用 JDK 17 或 JDK 8 均可）+ **Maven 3.8+**
- **MySQL 8.0+**：存账本、充值记录、提现记录和公开地址（不存任何私钥）
- **Redis 6.2+**：缓存充值地址和分布式锁，加快扫链速度
- **Apache Kafka 3.x**：负责把“扫区块 -> 解析交易 -> 入账”排队处理，防止区块高峰期丢单

### 懒人命令：如果你机器上有 Docker，3 条命令一键拉起 MySQL + Redis + Kafka

如果你还没有现成的中间件，直接复制执行：

```bash
# 1. 启动 MySQL 8.0（root 密码设为 ChangeMe_DbPass_2026）
docker run -d --name wallet-mysql -p 3306:3306 \
  -e MYSQL_ROOT_PASSWORD=ChangeMe_DbPass_2026 \
  -e MYSQL_DATABASE=manage \
  mysql:8.0 --character-set-server=utf8mb4 --collation-server=utf8mb4_general_ci

# 2. 启动 Redis 7
docker run -d --name wallet-redis -p 6379:6379 redis:7-alpine

# 3. 启动单节点 Kafka（无需安装 ZooKeeper）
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

## 2. 第 1 步：导入数据库表结构

把代码拉下来后，按下面顺序把 SQL 导入到同一个 `manage` 数据库里：

```bash
# 创建 manage 数据库（如果还没建）
mysql -h 127.0.0.1 -u root -p -e "CREATE DATABASE IF NOT EXISTS manage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"

# 1.（如果装管理后台）先导后台权限表与 18 条链菜单字典
mysql -h 127.0.0.1 -u root -p manage < wallet-central-admin/sql/ry_20240629.sql
mysql -h 127.0.0.1 -u root -p manage < wallet-central-admin/sql/quartz.sql
mysql -h 127.0.0.1 -u root -p manage < wallet-central-admin/sql/wallet_menu_dict.sql

# 2.（必导）导入钱包 9 张核心账务表和 18 条主链默认币种
mysql -h 127.0.0.1 -u root -p manage < wallet-central/manage_init.sql
```

---

## 3. 第 2 步：一键生成所有安全通信密钥

冷钱包和热钱包之间每次请求签名都会做**双向 RSA-2048 加密认证**，防止内网有人伪造提现请求。
**不用自己手动敲复杂的 `openssl` 再去拼接字符串**——直接复制下面这段脚本在终端运行，它会自动帮你生成好全套随机密钥并保存到 `~/.wallet-central/wallet-secrets.env`（仅当前用户可读 `0600`）：

```bash
mkdir -p ~/.wallet-central && chmod 700 ~/.wallet-central
TMP_KEY_DIR=$(mktemp -d)

openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TMP_KEY_DIR/hot_priv.pem" 2>/dev/null
openssl rsa -in "$TMP_KEY_DIR/hot_priv.pem" -pubout -out "$TMP_KEY_DIR/hot_pub.pem" 2>/dev/null
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TMP_KEY_DIR/cold_priv.pem" 2>/dev/null
openssl rsa -in "$TMP_KEY_DIR/cold_priv.pem" -pubout -out "$TMP_KEY_DIR/cold_pub.pem" 2>/dev/null

cat > ~/.wallet-central/wallet-secrets.env <<EOF
# 数据库密码（改成你自己的 MySQL 密码）
export WALLET_DB_PASSWORD="ChangeMe_DbPass_2026"

# 冷热钱包双向 RSA-2048 通信密钥（生产分机部署时：热钱包只需 HOT_PRIVATE + COOL_PUBLIC，冷钱包只需 COOL_PRIVATE + HOT_PUBLIC）
export WALLET_HOT_RSA_PRIVATE_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/hot_priv.pem" | tr -d '\n')"
export WALLET_HOT_RSA_PUBLIC_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/hot_pub.pem" | tr -d '\n')"
export WALLET_COOL_RSA_PRIVATE_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/cold_priv.pem" | tr -d '\n')"
export WALLET_COOL_RSA_PUBLIC_KEY="$(grep -v '^-----' "$TMP_KEY_DIR/cold_pub.pem" | tr -d '\n')"
export WALLET_TRANSPORT_SIGN_KEY="$(openssl rand -hex 24)"

# 冷钱包管理接口口令（用来调初始化/开锁/锁死/切多签接口）
export COLD_ADMIN_TOKEN="$(openssl rand -hex 24)"

# 和你的业务系统对接 Webhook 的签名密钥
export WALLET_HOOK_SECRET="$(openssl rand -hex 24)"

# 管理后台登录 JWT 令牌密钥
export WALLET_ADMIN_JWT_SECRET="$(openssl rand -hex 32)"
EOF

chmod 600 ~/.wallet-central/wallet-secrets.env
rm -rf "$TMP_KEY_DIR"
echo "密钥文件已生成至 ~/.wallet-central/wallet-secrets.env"
```

---

## 4. 第 3 步：编译项目并启动冷钱包（初始化保险箱）

### 4.1 编译打包 `wallet-central`

```bash
cd wallet-central
mvn clean install -DskipTests
```

### 4.2 启动冷钱包 `wallet-cold`

> **重要提醒**：正式上生产环境管真钱时，一定要加上 `export COLD_SANDBOX_ENABLED=false` 关掉本地测试模拟桩！如果是自己在电脑上无节点联调测试，保持默认 `true` 即可。

```bash
source ~/.wallet-central/wallet-secrets.env
export COLD_SANDBOX_ENABLED=false   # 本地沙箱测试时可设为 true

nohup java -jar wallet-cold/target/cold-wallet.jar > cold.log 2>&1 &
```

### 4.3 初始化冷钱包保险箱，并查看你的 18 条链热钱包地址

冷钱包刚启动时保险箱是空的，执行一次初始化（把下面密码换成你自己牢记的高强度主密码，**千万妥善保存**！）：

```bash
source ~/.wallet-central/wallet-secrets.env

# 1. 初始化保险箱（也可额外传 "mnemonic": "你的12个助记词..."）
curl -X POST http://127.0.0.1:8099/cold/vault/init \
  -H "Content-Type: application/json" \
  -H "X-Cold-Admin-Token: ${COLD_ADMIN_TOKEN}" \
  -d '{"passphrase": "请替换成你自己牢记的16位以上主密码!"}'

# 2. 查看系统为你生成的 18 条公链热钱包地址（复制保存，下一步启动热钱包要用！）
curl -s http://127.0.0.1:8099/cold/address/hot-wallets | jq .
```

> **以后冷钱包服务器如果重启了怎么办？**
> 重启后保险箱文件还在，不用再 `init`，只要调一次 `/cold/vault/unlock` 把密码输进去解锁即可（如果你用了 **Shamir 多人分片保管密码**，则由多位合伙人调 `/cold/vault/shamir/unlock-share` 联合解锁，详见 **[docs/API.md](./API.md)**）。

---

## 5. 第 4 步：按需启动你要开的公链热钱包

热钱包完全不碰私钥，启动任意一条链的热钱包只需要告诉它 4 个核心信息：
1. **区块链节点 RPC 地址**（比如 Infura / Alchemy / QuickNode / TronGrid 或你自己搭的节点）
2. **冷钱包内网地址**（`http://冷钱包内网IP:8099`）
3. **这条链的热钱包公开地址**（上一步 `hot-wallets` 查出来的地址，往里面转一点币用来给用户提现和垫付归集手续费）
4. **你的总归集收款地址**（`wallet.collectAddress`，推荐填你在硬件冷钱包里的总金库地址，用户充值地址里的钱会自动汇总到这里）

### 示例：启动以太坊热钱包 `wallet-eth`（接真实主网节点）

```bash
source ~/.wallet-central/wallet-secrets.env

# 填入上一步查出来的 ETH 热钱包地址
export ETH_HOT_WALLET_ADDRESS="0x你的ETH热钱包公开地址"

nohup java -jar wallet-eth/target/eth-wallet.jar \
  --eth.rpcAddress="https://eth-mainnet.g.alchemy.com/v2/你的API_KEY" \
  --cool.wallet.url="http://127.0.0.1:8099" \
  --wallet.collectAddress="0x你的冷钱包归集收款地址" \
  --wallet.confirm-blocks=12 \
  --wallet.hook.base-url="http://你的业务系统地址:9000" \
  > eth.log 2>&1 &
```

### 全部 18 条公链模块启动参数速查表

你需要开哪条链，就运行对应模块 `target/` 下的 jar 包，并配置表中对应的 RPC 与热钱包公开地址：

| 公链 | 模块目录 | 默认端口 | 节点地址配置项 & 热钱包公开地址环境变量 | 生产建议确认块数 |
| --- | --- | :---: | --- | :---: |
| **Ethereum** | `wallet-eth` | `8091` | `eth.rpcAddress` · `ETH_HOT_WALLET_ADDRESS` (`cold.eth.chain-id=1`) | `12` ~ `32` |
| **BNB Chain** | `wallet-bsc` | `8092` | `eth.rpcAddress` · `BNB_HOT_WALLET_ADDRESS` (`cold.bsc.chain-id=56`) | `15` |
| **TRON 波场** | `wallet-tron` | `8093` | `tronnode.grpc.endpoint` · `tron.trongrid.url` · `TRX_HOT_WALLET_ADDRESS` | `19` |
| **Bitcoin** | `wallet-btc` | `8094` | `btc.rcp.address` · `BTC_HOT_WALLET_ADDRESS` | `3` ~ `6` |
| **Solana** | `wallet-sol` | `8106` | `sol.rpcAddress` · `SOL_HOT_WALLET_ADDRESS` | `32` |
| **Sui** | `wallet-sui` | `8107` | `sui.rpcAddress` · `SUI_HOT_WALLET_ADDRESS` | `5` |
| **Aptos** | `wallet-apt` | `8108` | `apt.rpcAddress` · `APT_HOT_WALLET_ADDRESS` | `5` |
| **TON** | `wallet-ton` | `8109` | `ton.rpcAddress` · `ton.apiKey` · `TON_HOT_WALLET_ADDRESS` | `3` |
| **XRP** | `wallet-xrp` | `8110` | `xrp.rpcAddress` · `XRP_HOT_WALLET_ADDRESS` | `2` |
| **Polygon** | `wallet-polygon` | `8101` | `evm.wallet.rpc-address` · `POLYGON_HOT_WALLET_ADDRESS` | `64` |
| **Arbitrum** | `wallet-arb` | `8102` | `evm.wallet.rpc-address` · `ARB_HOT_WALLET_ADDRESS` | `15` |
| **Optimism** | `wallet-op` | `8103` | `evm.wallet.rpc-address` · `OP_HOT_WALLET_ADDRESS` | `15` |
| **Base** | `wallet-base` | `8104` | `evm.wallet.rpc-address` · `BASE_HOT_WALLET_ADDRESS` | `15` |
| **Avalanche** | `wallet-avax` | `8105` | `evm.wallet.rpc-address` · `AVAX_HOT_WALLET_ADDRESS` | `12` |
| **Litecoin** | `wallet-ltc` | `8111` | `ltc.rpcAddress` · `ltc.rpcUser` · `ltc.rpcPassword` · `LTC_HOT_WALLET_ADDRESS` | `6` |
| **Dogecoin** | `wallet-doge` | `8112` | `doge.rpcAddress` · `doge.rpcUser` · `doge.rpcPassword` · `DOGE_HOT_WALLET_ADDRESS` | `20` |
| **Filecoin** | `wallet-fil` | `8095` | `fil.rpcAddress` · `FIL_HOT_WALLET_ADDRESS` | `30` |
| **Aleo** | `wallet-aleo` | `8096` | `aleo.rpcHttpUrl` · `ALEO_HOT_WALLET_ADDRESS` | `10` |

---

## 6. 第 5 步：启动可视化运营管理后台（后端 + 前端网页）

### 6.1 启动后台后端 `wallet-central-admin`（默认 `8080` 端口）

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

### 6.2 构建前端网页 `wallet-central-admin-vue` 并用 Nginx 发布

```bash
cd wallet-central-admin-vue
npm install --legacy-peer-deps

# 本地开发预览可以直接运行：port=1024 npm run dev
# 生产环境打包成静态网页目录 dist/：
npm run build:prod
```

Nginx 配置直接抄下面这段（把 `/var/www/wallet-console/dist` 换成你实际的 `dist` 路径）：

```nginx
server {
    listen       80;
    server_name  你的后台内网域名或IP;

    root   /var/www/wallet-console/dist;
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
> 首次登录默认账号密码为 `admin` / `admin123` —— **登录进去第一件事请立刻在右上角个人中心修改密码！**

---

## 7. 第 6 步：如果你要开启“多签”，怎么配？（3 种方式任选）

在冷钱包 `wallet-cold` 的启动参数或 `application.properties` 中加上几行配置即可，**甚至可以对不同公链同时用不同的多签方式**：

### 场景 A：不想多花链上 Gas，希望所有提现必须 3 个风控官里至少 2 人签字才放行
```properties
cold.multisig.mode=POLICY_QUORUM
cold.multisig.threshold=2
cold.multisig.total-signers=3
```

### 场景 B：希望波场（TRX）和比特币（BTC）走链上公开透明的原生多签账户
```properties
cold.multisig.threshold=2
cold.multisig.total-signers=3
cold.multisig.chain-modes.TRX=ONCHAIN_MULTISIG
cold.multisig.chain-modes.BTC=ONCHAIN_MULTISIG
```
*(配好后调 `GET /cold/multisig/onchain/account?chainType=BTC` 就能拿到 `3...` 开头的比特币多签收款地址；调 `chainType=TRX` 就能拿到波场权限更新配置 JSON。)*

### 场景 C：希望全链采用机构级 MPC 门限签名（分片各自独立加密，内存永不拼出完整私钥，且零额外 Gas）
```properties
cold.multisig.mode=TSS_MPC
cold.multisig.threshold=2
cold.multisig.total-signers=3
```

---

## 8. 常见问题排错（FAQ）

1. **问：我想自己先在本地电脑体验一遍充值、回调、提现，没有区块链节点能跑吗？**
   - **答：完全可以！** 确保本地有 MySQL、Redis、Kafka 后，直接在 `wallet-central` 根目录运行 `./start-closed-loop.sh` 再运行 `./verify-closed-loop.sh`，系统内置了本地模拟链和模拟上游财务桩，5 分钟就能看到充币和提币全流程自动跑通。
2. **问：冷钱包重启后，热钱包提现报 `Cold wallet vault is SEALED / LOCKED` 怎么办？**
   - **答**：这是正常的安全保护！因为生产环境主密码不存硬盘，冷钱包重启后默认锁着保险箱。调一次 `POST /cold/vault/unlock`（或多人 Shamir 分片开锁）即可恢复。
3. **问：用户在链上转了 USDT（ERC-20 或 TRC-20），为什么没入账？**
   - **答**：去管理后台 **【币种配置】** 页面看一眼：你有没有把这条链的 USDT 合约地址（比如波场 `TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t`，类型选 `token`，精度填 `6`）加进去？只有加进币种表的代币合约，扫链程序才会认并入账。
4. **问：用户充值地址里只有 100 USDT，没有一分钱 ETH 或 TRX，系统怎么把它归集走？**
   - **答**：全自动处理！只要你在热钱包地址里放了少量 `ETH` / `TRX` 备付金，归集程序发现该充值地址有 `100 USDT` 但缺路费时，会自动先从热钱包打一笔精准的 Gas 过去（记录在【手续费转账】表里），下个周期 Gas 到账后立刻把 `100 USDT` 归集到你的冷钱包归集地址。
