#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVA21="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}/bin/java"
if [ ! -x "$JAVA21" ]; then
  JAVA21="java"
fi

LOG_DIR="${ROOT_DIR}/logs"
mkdir -p "${LOG_DIR}"

echo "[1/2] 启动冷钱包服务 + 上游业务钩子桩 + 本地模拟 EVM 链 (port 8099)..."
nohup "$JAVA21" -jar "${ROOT_DIR}/wallet-cold/target/cold-wallet.jar" > "${LOG_DIR}/wallet-cold.log" 2>&1 &
echo $! > "${LOG_DIR}/wallet-cold.pid"

for i in $(seq 1 30); do
  if curl -sf http://127.0.0.1:8099/mock-finance/overview >/dev/null 2>&1; then
    echo "  -> wallet-cold 已就绪 (PID $(cat "${LOG_DIR}/wallet-cold.pid"))"
    break
  fi
  sleep 1
done

echo "[2/2] 启动 ETH 热钱包引擎 (port 8091)..."
nohup "$JAVA21" -jar "${ROOT_DIR}/wallet-eth/target/eth-wallet.jar" > "${LOG_DIR}/wallet-eth.log" 2>&1 &
echo $! > "${LOG_DIR}/wallet-eth.pid"
echo "  -> wallet-eth 已启动 (PID $(cat "${LOG_DIR}/wallet-eth.pid"))，日志位于 ${LOG_DIR}/"
