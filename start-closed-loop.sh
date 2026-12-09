#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVA21="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}/bin/java"
if [ ! -x "$JAVA21" ]; then
  JAVA21="java"
fi

SECRETS_DIR="${HOME}/.wallet-central"
SECRETS_ENV="${SECRETS_DIR}/sandbox-secrets.env"
mkdir -p "${SECRETS_DIR}"
chmod 700 "${SECRETS_DIR}"

# 自动在仓库外 0600 权限目录生成本地传输 RSA-2048 密钥对与随机令牌（Git 仓库内零明文密钥）
if [ ! -f "${SECRETS_ENV}" ]; then
  echo "[0/3] 首次运行：正在 ${SECRETS_ENV} (chmod 0600) 生成本地双层 RSA-2048 通信密钥与随机金库口令..."
  TMP_KEY_DIR="$(mktemp -d)"
  trap 'rm -rf "${TMP_KEY_DIR}"' EXIT
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "${TMP_KEY_DIR}/hot_priv.pem" >/dev/null 2>&1
  openssl rsa -pubout -in "${TMP_KEY_DIR}/hot_priv.pem" -out "${TMP_KEY_DIR}/hot_pub.pem" >/dev/null 2>&1
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "${TMP_KEY_DIR}/cold_priv.pem" >/dev/null 2>&1
  openssl rsa -pubout -in "${TMP_KEY_DIR}/cold_priv.pem" -out "${TMP_KEY_DIR}/cold_pub.pem" >/dev/null 2>&1

  HOT_PRIV_B64=$(grep -v '^-----' "${TMP_KEY_DIR}/hot_priv.pem" | tr -d '\n')
  HOT_PUB_B64=$(grep -v '^-----' "${TMP_KEY_DIR}/hot_pub.pem" | tr -d '\n')
  COLD_PRIV_B64=$(grep -v '^-----' "${TMP_KEY_DIR}/cold_priv.pem" | tr -d '\n')
  COLD_PUB_B64=$(grep -v '^-----' "${TMP_KEY_DIR}/cold_pub.pem" | tr -d '\n')

  cat > "${SECRETS_ENV}" <<EOF
export WALLET_DB_PASSWORD="\${WALLET_DB_PASSWORD:-root123456}"
export WALLET_HOT_RSA_PRIVATE_KEY="${HOT_PRIV_B64}"
export WALLET_HOT_RSA_PUBLIC_KEY="${HOT_PUB_B64}"
export WALLET_COOL_RSA_PRIVATE_KEY="${COLD_PRIV_B64}"
export WALLET_COOL_RSA_PUBLIC_KEY="${COLD_PUB_B64}"
export WALLET_TRANSPORT_SIGN_KEY="$(openssl rand -hex 24)"
export WALLET_HOOK_SECRET="$(openssl rand -hex 32)"
export COLD_ADMIN_TOKEN="$(openssl rand -hex 24)"
export COLD_VAULT_PASSPHRASE="$(openssl rand -base64 32)"
EOF
  chmod 600 "${SECRETS_ENV}"
fi

# shellcheck disable=SC1090
source "${SECRETS_ENV}"

LOG_DIR="${ROOT_DIR}/logs"
mkdir -p "${LOG_DIR}"

echo "[1/3] 启动冷钱包隔离区 (Keystore V3 PBKDF2-HMAC-SHA512 + AES-256-GCM + BIP-44/SLIP-0010, port 8099)..."
nohup "$JAVA21" -jar "${ROOT_DIR}/wallet-cold/target/cold-wallet.jar" > "${LOG_DIR}/wallet-cold.log" 2>&1 &
echo $! > "${LOG_DIR}/wallet-cold.pid"

for i in $(seq 1 30); do
  if curl -sf http://127.0.0.1:8099/cold/vault/status >/dev/null 2>&1; then
    echo "  -> wallet-cold 已就绪 (PID $(cat "${LOG_DIR}/wallet-cold.pid"))"
    break
  fi
  sleep 1
done

echo "[2/3] 从冷钱包读取确定性派生的 ETH 热钱包公开地址 (m/44'/60'/1'/0/0，私钥永不出冷钱包)..."
export ETH_HOT_WALLET_ADDRESS
ETH_HOT_WALLET_ADDRESS=$(curl -sf http://127.0.0.1:8099/cold/address/hot-wallets | jq -r '.data.ETH')
echo "  -> ETH 热钱包公开出金地址: ${ETH_HOT_WALLET_ADDRESS}"

echo "[3/3] 启动 ETH 热钱包引擎（零私钥模式，port 8091）..."
nohup "$JAVA21" -jar "${ROOT_DIR}/wallet-eth/target/eth-wallet.jar" > "${LOG_DIR}/wallet-eth.log" 2>&1 &
echo $! > "${LOG_DIR}/wallet-eth.pid"
echo "  -> wallet-eth 已启动 (PID $(cat "${LOG_DIR}/wallet-eth.pid"))，日志位于 ${LOG_DIR}/"
