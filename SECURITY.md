# Security Policy

## Scope

Wallet Central manages cryptographic keys, offline transaction signing, and deposit/withdrawal clearing workflows across 18 blockchains. Security issues affecting key custody, signature verification, replay protection, token deposit parsing, or ledger accounting are treated with the highest priority.

## Built-In Cryptographic & Clearing Defenses

- **Authenticated Key Encryption (`AES-256-GCM`) & Zero-Leakage Redaction:** Private keys generated in `wallet-cold` are encrypted using `AES/GCM/NoPadding` with a fresh 96-bit `SecureRandom` IV and 128-bit authentication tag (`AESGCM:...`) derived from an in-memory master secret. Admin endpoints, Excel exports, Redis address caches, and signing payload `toString()` logs completely exclude and redact `private_key` material.
- **Dual-RSA Envelope + Nonce Anti-Replay:** Hot-to-cold signing requests are authenticated with the hot worker's RSA-2048 private key, encrypted with the cold enclave's RSA-2048 public key, sealed with a BCrypt parameter digest, and guarded by a **5-minute timestamp window + one-time nonce replay cache**.
- **Authenticated Vault Unlock & Production Sandbox Kill-Switch:** `POST /cold/vault/unlock` requires constant-time verified `X-Cold-Admin-Token` (`cold.admin-token`), and all local test endpoints (`/mock-evm-rpc`, `/mock-finance`) can be completely disabled in production via `cold.sandbox.enabled=false`.
- **Fake-Deposit Prevention:**
  - **EVM Chains:** ERC-20 / BEP-20 deposits are credited strictly from verified `receipt.getLogs()` `Transfer(address,address,uint256)` events — immune to non-reverting tokens that return `false` on `0` balance.
  - **XRP Ledger:** Credits strictly from `meta.delivered_amount` to defeat `tfPartialPayment` exploits.
- **Anti-Double-Spend & Atomic Clearing:** Deposits execute `deposit` + row-locked `account` + `notify` in one atomic DB transaction with composite idempotency keys. Withdrawals claim orders via independent `REQUIRES_NEW` optimistic CAS transitions (`SAVED → PENDING → HASHED`) prior to broadcast.
- **Constant-Time Webhook Verification & SSRF Guard:** `HookSignUtil.verify` uses constant-time `MessageDigest.isEqual` with a 5-minute freshness window, while webhook URL resolvers block non-HTTP(S) schemes and cloud metadata endpoints (`169.254.169.254`, `100.100.100.200`, `metadata.google.internal`).

## Production Security Baseline

Before deploying Wallet Central with real assets, operators **must** adhere to the following controls:

1. **Rotate All Default Credentials & Keys**
   - Generate fresh RSA-2048 keypairs (`REQUEST_PRIVATE_KEY` / `REQUEST_PUBLIC_KEY` and `COOL_PRIVATE_KEY` / `COOL_PUBLIC_KEY`), a unique `REQUEST_MD5_SIGN_KEY`, `cold.admin-token`, `WALLET_ADMIN_JWT_SECRET`, and `wallet.hook.secret`.
   - Never use built-in development secrets or Anvil/Hardhat test keys in staging or production environments.

2. **Isolate the Cold Wallet Enclave (`wallet-cold`)**
   - Deploy `wallet-cold` inside an air-gapped or allowlisted internal subnet reachable **only** by authorized hot-wallet worker IPs.
   - Set `cold.sandbox.enabled=false` and leave `cold.master-secret` blank on disk; unlock memory at boot via `POST /cold/vault/unlock` with `X-Cold-Admin-Token`.

3. **Blockchain Confirmation Finality**
   - Configure `wallet.confirm-blocks` per chain according to reorganization risk (`12`–`32` for Ethereum, `64`+ for Polygon, `32` `confirmed` for Solana, `19`+ for TRON, `3`–`6` for Bitcoin).

## Reporting a Vulnerability

Please **do not** open public GitHub issues for suspected security vulnerabilities. Report vulnerabilities privately via GitHub Security Advisories on the [wallet-central](https://github.com/dhlyf666666/wallet-central/security) repository with affected module(s), reproduction steps, and potential impact assessment.
