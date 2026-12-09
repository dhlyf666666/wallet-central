# 上游业务回调与拉取对接指南（Webhook & Java SPI）

你的主业务系统（交易所、商城支付后台、Web3 游戏服务器）不需要懂任何区块链 RPC、也不需要引钱包的任何私有 SDK——只要通过 **4 个简单的 HTTP JSON 接口**，就能和 Wallet Central 无缝打通充值与提现。

---

## 1. 三种接入方式，选最适合你的那一种

1. **方式一：HTTP 签名 Webhook（最推荐，跨语言通用）**
   - 不管你的后端是 **Go / Node.js / Python / PHP / Java**，只要在钱包配置文件填一行你的服务地址 `wallet.hook.base-url` 和签名密钥 `wallet.hook.secret` 就能直接用。
2. **方式二：Java Spring 接口扩展（适合同在一个 Java 工程内深度定制）**
   - 实现 `DepositArrivalHook` 和 `WithdrawLifecycleHook` 两个接口注册成 Spring Bean，你想直接发内部 RocketMQ、Kafka 或调 Dubbo/gRPC 都可以。
3. **方式三：本地独立运行模式（测试联调 / 纯人工托管场景）**
   - 当 `wallet.hook.base-url` 留空不填时自动生效，充值入账在钱包数据库内直接闭环，无需任何外部服务也能跑起来。

---

## 2. 配置项一览（写在热钱包配置或启动参数里）

| 配置项 | 默认值 | 大白话说明 |
| --- | --- | --- |
| `wallet.hook.enabled` | `true` | 总开关，是否开启回调通知与提现拉取 |
| `wallet.hook.app-id` | `wallet-central` | 请求头 `X-Wallet-App-Id` 与报文里的调用方名字 |
| `wallet.hook.secret` | *(必填)* | **两边约定的加密签名密钥**（防别人伪造假充值通知骗你加钱！） |
| `wallet.hook.base-url` | `""` | **你的业务系统地址**，例如 `http://10.0.0.5:9000`（配了它，下面 4 个路径会自动拼好） |
| `wallet.hook.timeout-ms` | `10000` | HTTP 请求超时毫秒数（默认 10 秒） |
| `wallet.hook.pull-batch-size` | `50` | 每次最多从你那里拉多少条待提现订单 |
| `wallet.hook.deposit-arrive-url` | `{base-url}/hook/deposit/arrive` | 可选：如果你不想用默认路径，可以单独指定完整 URL |
| `wallet.hook.withdraw-pull-url` | `{base-url}/hook/withdraw/pull` | 可选：单独指定提现拉取 URL |
| `wallet.hook.withdraw-push-url` | `{base-url}/hook/withdraw/push` | 可选：单独指定提现上链回推 URL |
| `wallet.hook.withdraw-cancel-url` | `{base-url}/hook/withdraw/cancel` | 可选：单独指定提现撤销通知 URL |

---

## 3. 签名校验怎么算？（附 4 种语言现成代码，直接复制）

钱包发给你的每一个 `POST` 请求，JSON 外壳都统一长这样：

```json
{
  "appId": "wallet-central",
  "chain": "ETH",
  "eventType": "DEPOSIT_ARRIVED",
  "timestamp": 1733683200000,
  "nonce": "8f3c1e7b9a4d4c20b1e2f3a4b5c6d7e8",
  "sign": "d9e9827e01f4d6e0fa245d98772d25a1008dd00c8aa079cccda1cfb843ed9e41",
  "data": { ...具体数据... }
}
```

### 验签只需要 3 步：
1. 把 `data` 里的字段按**字段名英文字母升序**排好，转成**不带多余空格**的 JSON 字符串 `payloadJson`（若 `data` 为 `null` 则取空字符串 `""`）；
2. 用竖线 `|` 把 6 项拼成一行：`appId|chain|eventType|timestamp|nonce|payloadJson`；
3. 用你们约定的 `secret` 计算 `HMAC-SHA256` 小写十六进制字符串，跟请求里的 `sign` 对比（同时建议检查 `timestamp` 与当前时间相差不超过 5 分钟，防止重放）。

### Node.js / TypeScript 验签代码
```javascript
const crypto = require('crypto');

function verifyWalletWebhook(envelope, secret) {
  // 1. 按 key 字母升序生成紧凑 JSON
  const data = envelope.data;
  let payloadJson = '';
  if (data !== null && data !== undefined) {
    const sorted = Object.keys(data).sort().reduce((acc, k) => {
      acc[k] = data[k];
      return acc;
    }, {});
    payloadJson = JSON.stringify(sorted);
  }
  // 2. 拼接待签原文
  const canonical = [
    envelope.appId || '',
    envelope.chain || '',
    envelope.eventType || '',
    String(envelope.timestamp || ''),
    envelope.nonce || '',
    payloadJson
  ].join('|');

  // 3. 计算 HMAC-SHA256 并做常量时间比对
  const expected = crypto.createHmac('sha256', secret).update(canonical, 'utf8').digest('hex');
  const actual = String(envelope.sign || '').toLowerCase();
  return expected.length === actual.length &&
    crypto.timingSafeEqual(Buffer.from(expected), Buffer.from(actual));
}
```

### Go 验签代码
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
		// Go 的 json.Marshal 对 map[string]any 默认就是按 key 字典序紧凑序列化！
		b, _ := json.Marshal(data)
		payloadJson = string(b)
	}
	canonical := fmt.Sprintf("%s|%s|%s|%d|%s|%s", appId, chain, eventType, timestamp, nonce, payloadJson)
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(canonical))
	expected := hex.EncodeToString(mac.Sum(nil))
	return hmac.Equal([]byte(expected), []byte(strings.ToLower(sign)))
}
```

### Python 验签代码
```python
import hashlib, hmac, json

def verify_wallet_webhook(envelope: dict, secret: str) -> bool:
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

### Java 验签代码
如果你的业务也是 Java，直接引入或复制 `wallet-model` 中的工具类一行搞定：
```java
boolean ok = HookSignUtil.verify(envelope, secret);
```

---

## 4. 四个业务接口字段详解

### 4.1 充值到账通知：`POST /hook/deposit/arrive`
- **什么时候调你**：链上有人往你分配出去的充值地址转了币，且达到了安全确认块数。
- **`eventType`**：`DEPOSIT_ARRIVED`
- **`data` 示例**：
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
- **注意事项**：
  1. `amount` 已经是人类可读的正常金额（如 `1.25` 个 ETH），无需再换算精度；
  2. 请用 `(chainType, txid, address)` 做防重幂等！处理成功后返回 `{"code": 0, "message": "success", "data": true}`。
  3. 如果你的接口临时报错或超时，钱包会自动阶梯重试最多 10 次；超过 10 次后可在管理后台【回调通知】页面一键点重推。

---

### 4.2 提现单拉取：`POST /hook/withdraw/pull`
- **什么时候调你**：每条链的热钱包定时来问你有没有审核通过的新提现单。
- **`eventType`**：`WITHDRAW_PULL`
- **钱包传给你的 `data`**：`{ "lastId": 1000, "limit": 50 }`（同时外层 `"chain": "ETH"` 指明当前来拉哪条链）。
- **你返回的 JSON**：把你库里归属该 `chain`、审核已通过、且 `id > lastId` 的提现单按 `id` 升序返回：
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
  *(主链币 `transactionType=0, contractAddress="0"`；代币 `transactionType=1, contractAddress="代币合约地址"`)*

---

### 4.3 提现已打款上链回传哈希：`POST /hook/withdraw/push`
- **什么时候调你**：钱包完成离线冷签并成功广播上链拿到 `txHash` 后。
- **`eventType`**：`WITHDRAW_PUSH`
- **`data` 示例**：
```json
{
  "bizId": 1001,
  "withdrawId": 2130381456424955905,
  "address": "0x3C44CdDdB6a900fa2b585dd299e03d12FA4293BC",
  "amount": 0.45,
  "hash": "0x78a5c91fc9ee9352700300e830febbad17514a114e2047d88c123967c8d5a3ef"
}
```
- **你返回**：`{"code": 0, "message": "success", "data": true}`。

---

### 4.4 提现人工撤销通知：`POST /hook/withdraw/cancel`
- **什么时候调你**：当某笔提现还没有广播上链（比如热钱包余额不足挂起），管理员在钱包后台把它点成了“撤销”时，通知你给用户解冻退回余额。
- **`eventType`**：`WITHDRAW_CANCEL`
- **`data` 示例**：`{ "id": 1001, "withdrawId": 2130381456424955905, "reason": "CANCELLED_BY_WALLET" }`
- **你返回**：`{"code": 0, "message": "success", "data": true}`。

---

## 5. Java Spring 进程内直连扩展（可选）

如果你直接在 Java 里二开，写一个 `@Component` 实现 `DepositArrivalHook` 即可自动替代默认 HTTP Webhook：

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
        // 在这里直接发你内部的 MQ 或调 RPC
        return HookDeliveryResult.ok("SENT_OK");
    }
}
```
