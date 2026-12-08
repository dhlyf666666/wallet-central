# 业务钩子接入规范（Hook SPI & Signed Webhook）

Wallet Central 通过标准化的钩子层解耦底层区块链交互与上层业务账务系统（如中心化交易所、商户收银台、游戏资产后台）。核心接口位于 `wallet-service` 模块的 `com.dhlyf.walletservice.hook` 包下。

系统提供三种接入模式，可按团队架构自由选型：

1. **HTTP Webhook 模式（推荐跨语言 / 微服务架构）**：仅需在 `application.properties` 配置上游服务地址与签名密钥。
2. **Spring Bean SPI 模式（推荐同技术栈定制 / 自定义 MQ 或 RPC）**：在 Spring 容器中实现 `DepositArrivalHook` 与 `WithdrawLifecycleHook` 接口即可自动接管。
3. **本地独立闭环模式（开发联调 / 纯托管后台场景）**：当未配置外部 `wallet.hook.base-url` 时自动启用，所有账务流转在本地数据库闭环完成，通过管理控制台人工或 API 录入提现单。

---

## 1. 配置项说明（`wallet.hook.*`）

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `wallet.hook.enabled` | `true` | 是否启用业务钩子回调与拉取 |
| `wallet.hook.app-id` | `wallet-central` | 请求头与签名信封中的调用方标识 |
| `wallet.hook.secret` | `wallet-hook-default-secret` | **生产必改**：HMAC-SHA256 共享签名密钥 |
| `wallet.hook.timeout-ms` | `10000` | HTTP Webhook 超时时间（毫秒） |
| `wallet.hook.pull-batch-size` | `50` | 单次增量拉取提现单最大条数 |
| `wallet.hook.base-url` | `""` | 上游业务系统基础地址（配置后自动拼接默认路径；留空则启用本地闭环模式） |
| `wallet.hook.deposit-arrive-url` | `{base-url}/hook/deposit/arrive` | 可选：单独覆盖充值到账回调完整 URL |
| `wallet.hook.withdraw-pull-url` | `{base-url}/hook/withdraw/pull` | 可选：单独覆盖提现拉取完整 URL |
| `wallet.hook.withdraw-push-url` | `{base-url}/hook/withdraw/push` | 可选：单独覆盖提现上链哈希回推完整 URL |
| `wallet.hook.withdraw-cancel-url` | `{base-url}/hook/withdraw/cancel` | 可选：单独覆盖提现撤销回调完整 URL |

---

## 2. HTTP Webhook 通信协议与验签算法

### 2.1 统一请求信封（`HookEnvelope<T>`）

所有请求均采用 `POST`，`Content-Type: application/json`，并附带请求头 `X-Wallet-App-Id`：

```json
{
  "appId": "wallet-central",
  "chain": "ETH",
  "eventType": "DEPOSIT_ARRIVED",
  "timestamp": 1733683200000,
  "nonce": "8f3c1e7b9a4d4c20b1e2f3a4b5c6d7e8",
  "sign": "d9e9827e01f4d6e0fa245d98772d25a1008dd00c8aa079cccda1cfb843ed9e41",
  "data": {}
}
```

### 2.2 HMAC-SHA256 验签规则

1. 将 `data` 对象按**字段名字典序（ASCII 升序）**序列化为紧凑无空格的 JSON 字符串 `payloadJson`（若 `data` 为 `null` 则取空串 `""`）。
2. 使用竖线 `|` 依次拼接 6 个字段生成待签原文 `canonical`：
   ```text
   canonical = appId + "|" + chain + "|" + eventType + "|" + timestamp + "|" + nonce + "|" + payloadJson
   ```
3. 使用共享密钥 `secret` 计算 `HMAC-SHA256` 十六进制小写摘要，与请求体中的 `sign` 比对（建议同时校验 `|now - timestamp| <= 300_000 ms` 并基于 `nonce` 防重放）。

#### Python 接收端验签示例

```python
import hashlib
import hmac
import json

def verify_wallet_hook(envelope: dict, secret: str) -> bool:
    data = envelope.get("data")
    payload_json = "" if data is None else json.dumps(data, separators=(",", ":"), sort_keys=True)
    canonical = "|".join([
        envelope.get("appId", ""),
        envelope.get("chain", ""),
        envelope.get("eventType", ""),
        str(envelope.get("timestamp", "")),
        envelope.get("nonce", ""),
        payload_json,
    ])
    expected = hmac.new(secret.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, envelope.get("sign", "").lower())
```

Java 接收端可直接使用 `wallet-model` 模块提供的 `HookSignUtil.verify(envelope, secret)`。

---

## 3. 四大业务钩子报文契约

### 3.1 充值到账回调（`POST /hook/deposit/arrive`）

- **`eventType`**: `DEPOSIT_ARRIVED`
- **重试机制**：基于 `notify` 表持久化投递。上游返回 HTTP `200` 且 JSON `code` 为 `0`（或 `200`）时标记成功（`status = 1`）；否则累加 `error_count` 并在后续调度周期自动重试，连续失败满 10 次后标记为异常终止（`status = 3`），可通过管理后台人工重置重推。
- **`data` 字段示例**：
  ```json
  {
    "address": "0x3b5667402df2B857549669f15Ec720731d2ab7f8",
    "amount": 1.25,
    "blockHeight": 101,
    "chainType": "ETH",
    "contractAddress": "0",
    "depositId": 2130381458975092737,
    "fromAddress": "0x70997970C51812dc3A010C7d01b50e0d17dc79C8",
    "symbol": "ETH",
    "transactionType": 0,
    "txid": "0xcf48b8da3c52be7f0c8f3baa7aae30e77546149677a9d3af4ffad7223e89d0d8"
  }
  ```
  > **幂等建议**：上游入账请以 `(chainType, txid, address)` 作为唯一幂等键。
- **成功响应**：
  ```json
  { "code": 0, "message": "success", "data": true }
  ```

### 3.2 提现单增量拉取（`POST /hook/withdraw/pull`）

- **`eventType`**: `WITHDRAW_PULL`
- **`data` 请求字段**：
  ```json
  { "lastId": 1000, "limit": 50 }
  ```
  热钱包会自动查询本地 `withdraw` 表中当前公链已入库的最大 `biz_id` 作为 `lastId`，上游只需返回审核通过、归属该 `chain` 且 `id > lastId` 的提现单列表。
- **响应格式**：
  ```json
  {
    "code": 0,
    "message": "success",
    "data": [
      {
        "id": 1001,
        "chainType": "ETH",
        "transactionType": 0,
        "address": "0x3C44CdDdB6a900fa2b585dd299e03d12FA4293BC",
        "realMoney": 0.45,
        "contractAddress": "0"
      }
    ]
  }
  ```
  *注：`transactionType` 为 `0` 代表主链原生币，`1` 代表合约代币（此时 `contractAddress` 需与 `coin` 表配置的合约地址一致）。*

### 3.3 提现广播上链回推（`POST /hook/withdraw/push`）

- **`eventType`**: `WITHDRAW_PUSH`
- **`data` 字段**：
  ```json
  {
    "address": "0x3C44CdDdB6a900fa2b585dd299e03d12FA4293BC",
    "amount": 0.45,
    "bizId": 1001,
    "hash": "0x78a5c91fc9ee9352700300e830febbad17514a114e2047d88c123967c8d5a3ef",
    "withdrawId": 2130381456424955905
  }
  ```
- **成功响应**：`{"code": 0, "message": "success", "data": true}`（钱包侧收到后将提现状态从 `2 HASHED` 流转为 `3 PUSHED`）。

### 3.4 提现撤销回调（`POST /hook/withdraw/cancel`）

- **`eventType`**: `WITHDRAW_CANCEL`
- **触发时机**：运维人员在管理后台将尚未上链（或余额不足挂起）的提现单状态置为 `4 (WAIT_CANCEL)` 时触发，用于通知上游业务系统解冻并退回用户余额。
- **`data` 字段**：
  ```json
  {
    "id": 1001,
    "reason": "CANCELLED_BY_WALLET",
    "withdrawId": 2130381456424955905
  }
  ```
- **成功响应**：`{"code": 0, "message": "success", "data": true}`（钱包侧收到后将状态流转为 `5 CANCEL`）。

---

## 4. 通过 Java Spring Bean SPI 自定义扩展

如果你希望直接通过 RocketMQ、Kafka、gRPC 或本地事务对接，只需实现对应接口并声明为 Spring Bean，默认实现会自动退让：

```java
@Component
public class CustomDepositArrivalHook implements DepositArrivalHook {

    @Override
    public Notify buildDepositNotify(Deposit deposit, Chain chain) {
        Notify notify = new Notify();
        notify.setChainType(chain.name());
        notify.setUrl("mq://deposit-topic");
        notify.setParams(JSONObject.toJSONString(deposit));
        notify.setApplicationType("application/json");
        notify.setStatus(0);
        notify.setErrorCount(0);
        notify.setMessage("");
        return notify;
    }

    @Override
    public HookDeliveryResult deliver(Notify notify) {
        // 自定义发送到内部消息队列或 RPC 服务
        return HookDeliveryResult.ok("SENT_TO_INTERNAL_MQ");
    }
}
```
