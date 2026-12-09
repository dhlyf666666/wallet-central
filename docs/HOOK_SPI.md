# 上游业务回调与 SPI 集成规范（Webhook & Java SPI）

Wallet Central 通过标准化的业务钩子网关（Hook Gateway）将底层多链清结算引擎与上游核心账务系统（如交易撮合账本、商户支付中心、Web3 资产平台）完全解耦，无需引入任何私有 RPC 客户端依赖。

---

## 1. 三种标准集成模式

1. **签名 HTTP Webhook 模式（推荐，跨语言微服务架构通用）**
   - 适用于 **Go / Node.js / Python / PHP / Java** 等任意技术栈；仅需在热钱包配置上游基础地址 `wallet.hook.base-url` 与共享签名密钥 `wallet.hook.secret` 即可启用。
2. **Spring Bean SPI 进程内扩展模式（同工程深度定制）**
   - 实现 `DepositArrivalHook` 与 `WithdrawLifecycleHook` 接口并声明为 Spring Bean，可直接对接企业内部 RocketMQ、Kafka 或 gRPC 服务。
3. **本地自治闭环模式（开发联调 / 纯独立托管后台场景）**
   - 未配置 `wallet.hook.base-url` 时自动生效，充值入账与账务流转在钱包本地数据库内完整闭环。

---

## 2. 配置参数参考（`wallet.hook.*`）

| 配置参数 | 默认值 | 参数说明 |
| --- | --- | --- |
| `wallet.hook.enabled` | `true` | 是否启用上下游业务 Webhook 回调与提现增量拉取 |
| `wallet.hook.app-id` | `wallet-central` | 请求头 `X-Wallet-App-Id` 及签名信封中的调用方应用标识 |
| `wallet.hook.secret` | *(生产必填)* | **`HMAC-SHA256` 共享签名密钥**（用于双向报文完整性与身份校验） |
| `wallet.hook.base-url` | `""` | 上游业务网关基础 URL，例如 `http://internal-biz-gateway:9000` |
| `wallet.hook.timeout-ms` | `10000` | HTTP Webhook 请求超时时间（毫秒） |
| `wallet.hook.pull-batch-size` | `50` | 单次增量拉取待出金订单的最大批次条数 |
| `wallet.hook.deposit-arrive-url` | `{base-url}/hook/deposit/arrive` | 可选：单独覆盖充值到账回调完整端点 URL |
| `wallet.hook.withdraw-pull-url` | `{base-url}/hook/withdraw/pull` | 可选：单独覆盖提现订单拉取完整端点 URL |
| `wallet.hook.withdraw-push-url` | `{base-url}/hook/withdraw/push` | 可选：单独覆盖提现广播哈希回推完整端点 URL |
| `wallet.hook.withdraw-cancel-url` | `{base-url}/hook/withdraw/cancel` | 可选：单独覆盖提现撤销回调完整端点 URL |

---

## 3. 报文信封规范与多语言 `HMAC-SHA256` 验签实现

所有回调与拉取请求均采用 `POST`（`Content-Type: application/json`），统一封装为 `HookEnvelope<T>` 结构：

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

### 规范化验签步骤
1. 将 `data` 对象按**属性名 ASCII 字典序升序**序列化为紧凑无空白字符的 JSON 字符串 `payloadJson`（若 `data` 为 `null` 则取空串 `""`）；
2. 按顺序拼接待签原文：`appId|chain|eventType|timestamp|nonce|payloadJson`；
3. 使用共享密钥 `secret` 计算 `HMAC-SHA256` 小写十六进制摘要，并与请求报文中的 `sign` 执行常量时间比对（建议同时校验 `|now - timestamp| <= 300000 ms` 时间窗及 `nonce` 唯一性以防御重放攻击）。

### Node.js / TypeScript 验签参考实现
```javascript
const crypto = require('crypto');

function verifyWalletWebhook(envelope, secret) {
  const data = envelope.data;
  let payloadJson = '';
  if (data !== null && data !== undefined) {
    const sorted = Object.keys(data).sort().reduce((acc, k) => {
      acc[k] = data[k];
      return acc;
    }, {});
    payloadJson = JSON.stringify(sorted);
  }
  const canonical = [
    envelope.appId || '',
    envelope.chain || '',
    envelope.eventType || '',
    String(envelope.timestamp || ''),
    envelope.nonce || '',
    payloadJson
  ].join('|');

  const expected = crypto.createHmac('sha256', secret).update(canonical, 'utf8').digest('hex');
  const actual = String(envelope.sign || '').toLowerCase();
  return expected.length === actual.length &&
    crypto.timingSafeEqual(Buffer.from(expected), Buffer.from(actual));
}
```

### Go 验签参考实现
```go
package webhook

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"strings"
)

func VerifyWalletWebhook(appId, chain, eventType string, timestamp int64, nonce, sign string, data map[string]any, secret string) bool {
	payloadJson := ""
	if data != nil {
		b, _ := json.Marshal(data) // Go 默认对 map 键按字典序紧凑序列化
		payloadJson = string(b)
	}
	canonical := fmt.Sprintf("%s|%s|%s|%d|%s|%s", appId, chain, eventType, timestamp, nonce, payloadJson)
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(canonical))
	expected := hex.EncodeToString(mac.Sum(nil))
	return hmac.Equal([]byte(expected), []byte(strings.ToLower(sign)))
}
```

### Python 验签参考实现
```python
import hashlib, hmac, json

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
    return hmac.compare_digest(expected, str(envelope.get("sign", "")).lower())
```

### Java 验签参考实现
```java
boolean verified = HookSignUtil.verify(envelope, secret);
```

---

## 4. 四大清结算回调契约

### 4.1 充值到账回调：`POST /hook/deposit/arrive`
- **触发条件**：链上转入交易命中平台托管充值地址，达到设定确认块数并完成本地分户账本入账后异步投递。
- **`eventType`**：`DEPOSIT_ARRIVED`
- **`data` 字段示例**：
```json
{
  "depositId": 2130381458975092737,
  "chainType": "ETH",
  "symbol": "ETH",
  "transactionType": 0,
  "fromAddress": "0x70997970C51812dc3A010C7d01b50e0d17dc79C8",
  "address": "0x3b5667402df2B857549669f15Ec720731d2ab7f8",
  "amount": 1.25,
  "contractAddress": "0",
  "txid": "0xcf48b8da3c52be7f0c8f3baa7aae30e77546149677a9d3af4ffad7223e89d0d8",
  "blockHeight": 21450101
}
```
- **投递保障与幂等要求**：
  1. `amount` 为按币种精度折算后的标准十进制金额；
  2. 上游服务须以 `(chainType, txid, address)` 建立唯一幂等约束；处理成功后返回 `{"code": 0, "message": "success", "data": true}`；
  3. 若上游超时或返回非成功状态码，系统基于 `notify` 表执行指数退避持久化重试（上限 10 次），亦支持通过管理中台人工重置重推。

---

### 4.2 待出金提现单增量拉取：`POST /hook/withdraw/pull`
- **触发条件**：各公链热钱包定时以本地已入库的最大 `biz_id` 作为游标增量拉取待处理提现单。
- **`eventType`**：`WITHDRAW_PULL`
- **请求 `data` 结构**：`{ "lastId": 1000, "limit": 50 }`
- **上游响应结构**：返回归属请求信封 `chain`、已完成风控审批且 `id > lastId` 的提现单列表（按 `id` 升序排列）：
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
  *（注：`transactionType = 0` 表示主链原生币，`contractAddress` 传 `"0"`；`transactionType = 1` 表示合约代币，`contractAddress` 传对应代币合约地址。）*

---

### 4.3 提现广播上链哈希回推：`POST /hook/withdraw/push`
- **触发条件**：热钱包获取冷钱包离线签名并成功向区块链网络广播交易获得 `txHash` 后触发。
- **`eventType`**：`WITHDRAW_PUSH`
- **`data` 字段示例**：
```json
{
  "bizId": 1001,
  "withdrawId": 2130381456424955905,
  "address": "0x3C44CdDdB6a900fa2b585dd299e03d12FA4293BC",
  "amount": 0.45,
  "hash": "0x78a5c91fc9ee9352700300e830febbad17514a114e2047d88c123967c8d5a3ef"
}
```
- **标准确认响应**：`{"code": 0, "message": "success", "data": true}`。

---

### 4.4 提现人工撤销回调：`POST /hook/withdraw/cancel`
- **触发条件**：运维或风控人员在管理中台将尚未广播上链的异常/挂起提现单置为 `4 (WAIT_CANCEL)` 时触发，用于通知上游系统解冻并退回用户余额。
- **`eventType`**：`WITHDRAW_CANCEL`
- **`data` 字段示例**：`{ "id": 1001, "withdrawId": 2130381456424955905, "reason": "CANCELLED_BY_WALLET" }`
- **标准确认响应**：`{"code": 0, "message": "success", "data": true}`。

---

## 5. Spring Bean SPI 进程内扩展

若需在 Java 进程内自定义消息中间件投递逻辑，直接注册实现类即可覆盖默认 HTTP Webhook 适配器：

```java
@Component
public class CustomDepositArrivalHook implements DepositArrivalHook {

    @Override
    public Notify buildDepositNotify(Deposit deposit, Chain chain) {
        Notify notify = new Notify();
        notify.setChainType(chain.name());
        notify.setUrl("mq://internal-deposit-topic");
        notify.setParams(JSONObject.toJSONString(deposit));
        notify.setApplicationType("application/json");
        notify.setStatus(0);
        notify.setErrorCount(0);
        notify.setMessage("");
        return notify;
    }

    @Override
    public HookDeliveryResult deliver(Notify notify) {
        // 自定义投递至企业内部 MQ 或 RPC 服务
        return HookDeliveryResult.ok("DELIVERED_TO_INTERNAL_MQ");
    }
}
```
