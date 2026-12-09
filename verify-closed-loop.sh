#!/usr/bin/env bash
set -euo pipefail

COLD_URL="http://127.0.0.1:8099"

echo "=== [Step 1] 调用冷钱包 Keystore V3 按 BIP-44/SLIP-0010 派生 ETH 充值地址（数据库 100% 零私钥） ==="
ALLOC_RESP=$(curl -sf -X POST "${COLD_URL}/cold/address/allocate" \
  -H "Content-Type: application/json" \
  -d '{"chainType":"ETH"}')
echo "分配结果: ${ALLOC_RESP}"
DEPOSIT_ADDR=$(echo "${ALLOC_RESP}" | jq -r '.data.address')

echo "=== [Step 2] 在模拟 EVM 链上向该充值地址打入 1.25 ETH ==="
FAUCET_RESP=$(curl -sf -X POST "${COLD_URL}/mock-evm-rpc/faucet" \
  -H "Content-Type: application/json" \
  -d "{\"toAddress\":\"${DEPOSIT_ADDR}\",\"amount\":1.25}")
echo "链上出块: ${FAUCET_RESP}"

echo "=== [Step 3] 在模拟上游业务系统提交一笔 0.45 ETH 提现申请（待提现钩子拉取） ==="
WD_RESP=$(curl -sf -X POST "${COLD_URL}/mock-finance/orders/withdraw" \
  -H "Content-Type: application/json" \
  -d '{"chainType":"ETH","transactionType":0,"address":"0x3C44CdDdB6a900fa2b585dd299e03d12FA4293BC","amount":0.45}')
echo "上游提现单: ${WD_RESP}"

WD_ID=$(echo "${WD_RESP}" | jq -r '.data.order.id')

echo "=== [Step 4] 等待热钱包定时任务完成：扫块 -> Kafka入账 -> 充值到账钩子回调 -> 提现拉取 -> 冷签上链 -> 哈希回推钩子 ==="
for i in $(seq 1 40); do
  OVERVIEW=$(curl -sf "${COLD_URL}/mock-finance/overview")
  DEP_COUNT=$(echo "${OVERVIEW}" | jq --arg addr "${DEPOSIT_ADDR}" '[.data.receivedDepositCallbacks[] | select(.address == $addr)] | length')
  WD_STATUS=$(echo "${OVERVIEW}" | jq -r --argjson wid "${WD_ID}" '([.data.upstreamWithdrawOrders[] | select(.order.id == $wid)][0].status) // "NONE"')
  if [ "${DEP_COUNT}" -ge 1 ] && [ "${WD_STATUS}" = "ON_CHAIN_HASHED" ]; then
    echo ">>> 闭环验证全部达成！(耗时 $((i*2))s)"
    echo "${OVERVIEW}" | jq .
    exit 0
  fi
  sleep 2
done

echo "当前上游钩子接收状态:"
curl -sf "${COLD_URL}/mock-finance/overview" | jq .
exit 1
