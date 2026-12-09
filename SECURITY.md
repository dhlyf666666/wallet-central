# Security Policy

## Scope

Wallet Central manages cryptographic keys, offline transaction signing, and deposit/withdrawal clearing workflows across 18 blockchains. Security issues affecting key custody, signature verification, replay protection, token deposit parsing, or ledger accounting are treated with the highest priority.

## Built-In Cryptographic & Clearing Defenses

- **Zero-Private-Key Database & Hot-Wallet Architecture:** Neither the shared MySQL `manage` database (`address` table stores only public `address`, `hd_path`, and `key_fingerprint`), nor Redis, nor any of the 18 hot wallets, nor any `application.properties` file, nor any network request ever stores or transmits private keys (not plaintext, and not ciphertext).
- **Cold Wallet Encrypted Keystore V3 (`PBKDF2-HMAC-SHA512` + `AES-256-GCM`) & HD Derivation (`BIP-32` / `BIP-44` / `SLIP-0010`):**
  - Inside `wallet-cold`, a single 512-bit Master HD Seed deterministically derives all 18 chains' user deposit addresses (`m/44'/{coinType}'/0'/...`) and hot payout wallets (`m/44'/{coinType}'/1'/...`).
  - On disk, the cold wallet seed is sealed inside a POSIX `0600` Keystore V3 file (`keystore.v3.json`) encrypted with `AES/GCM/NoPadding` (96-bit random IV, 128-bit auth tag, AAD-bound) under a 256-bit KEK derived from the operator's passphrase via **`PBKDF2WithHmacSHA512` (210,000 iterations + 256-bit random salt)**.
  - Child private keys are derived transiently in volatile RAM strictly during transaction signing and immediately wiped via `Arrays.fill(keyBytes, (byte) 0)` in `finally` blocks; calling `POST /cold/vault/lock` zeroes the in-memory Master Seed.
- **Pluggable 3-Mode Multi-Signature & Threshold Custody (`cold.multisig.mode` & `cold.multisig.chain-modes.<CHAIN>`):**
  - **`POLICY_QUORUM` + GF($2^8$) Shamir Secret Sharing:** Splits the cold wallet secret into `M-of-N` checksummed GF($2^8$) (`0x11B`) shares (`POST /cold/vault/shamir/split` & `/unlock-share`) and enforces `M-of-N` detached `Ed25519` risk-officer approval signatures (`WALLET_CENTRAL_QUORUM_V1`) with one-time consumption anti-replay across all 18 chains.
  - **`ONCHAIN_MULTISIG`:** Produces protocol-native / smart-contract multi-signatures (EVM Safe EIP-712 `SafeTx` ascending-owner `execTransaction`, TRON account permission multi-sig, BTC/LTC/DOGE BIP-67 P2SH `OP_CHECKMULTISIG`, Sui `0x03` MultiSig, Aptos `0x01` MultiEd25519, XRPL `SMT\0` `Signers`).
  - **`TSS_MPC`:** Executes 2-round $(t, n)$ Threshold `secp256k1` ECDSA and 2-round Threshold `Ed25519` FROST partial-signature aggregation over independently encrypted `AES-256-GCM` scalar shards (`mpc-shard-{i}.v3.json`, `0600`) without reconstructing the full private key in memory.
- **Dual-RSA Envelope + Nonce Anti-Replay:** Hot-to-cold signing requests carry **only** the unsigned transaction and public `fromAddress`, authenticated with the hot wallet's RSA-2048 private key, encrypted with the cold wallet's RSA-2048 public key, sealed with a BCrypt digest, and guarded by a **5-minute timestamp window + one-time nonce replay cache**.
- **Authenticated Cold Wallet Lifecycle & Production Sandbox Kill-Switch:** `/cold/vault/init`, `/cold/vault/unlock`, `/cold/vault/lock`, and `/cold/vault/import-key` require constant-time verified `X-Cold-Admin-Token` (`COLD_ADMIN_TOKEN`), and all local test endpoints (`/mock-evm-rpc`, `/mock-finance`) are disabled in production via `COLD_SANDBOX_ENABLED=false`.
- **Fake-Deposit Prevention:**
  - **EVM Chains:** ERC-20 / BEP-20 deposits are credited strictly from verified `receipt.getLogs()` `Transfer(address,address,uint256)` events — immune to non-reverting tokens that return `false` on `0` balance.
  - **XRP Ledger:** Credits strictly from `meta.delivered_amount` to defeat `tfPartialPayment` exploits.
- **Anti-Double-Spend & Atomic Clearing:** Deposits execute `deposit` + row-locked `account` + `notify` in one atomic DB transaction with composite idempotency keys. Withdrawals claim orders via independent `REQUIRES_NEW` optimistic CAS transitions (`SAVED → PENDING → HASHED`) prior to broadcast.
- **Constant-Time Webhook Verification & SSRF Guard:** `HookSignUtil.verify` uses constant-time `MessageDigest.isEqual` with a 5-minute freshness window, while webhook URL resolvers block non-HTTP(S) schemes and cloud metadata endpoints (`169.254.169.254`, `100.100.100.200`, `metadata.google.internal`).

## Production Security Baseline

Before deploying Wallet Central with real assets, operators **must** adhere to the following controls:

1. **Externalized Secrets & Transport Keys Only**
   - Inject fresh RSA-2048 transport keypairs (`WALLET_HOT_RSA_*`, `WALLET_COOL_RSA_*`), `WALLET_TRANSPORT_SIGN_KEY`, `COLD_ADMIN_TOKEN`, `WALLET_ADMIN_JWT_SECRET`, and `WALLET_HOOK_SECRET` via KMS / Vault / Secret Manager environment variables. Never commit secrets or `.env` files to source control.

2. **Isolate & Seal the Cold Wallet (`wallet-cold`)**
   - Deploy `wallet-cold` inside an air-gapped or allowlisted internal subnet reachable **only** by authorized hot-wallet server IPs.
   - Set `COLD_SANDBOX_ENABLED=false` and leave `COLD_VAULT_PASSPHRASE` unset on disk so `wallet-cold` boots in **`SEALED`** mode; initialize/unlock in RAM via `POST /cold/vault/init` or `POST /cold/vault/unlock` with `X-Cold-Admin-Token` and back up your BIP-39 mnemonic offline on metal/paper.

3. **Blockchain Confirmation Finality**
   - Configure `wallet.confirm-blocks` per chain according to reorganization risk (`12`–`32` for Ethereum, `64`+ for Polygon, `32` `confirmed` for Solana, `19`+ for TRON, `3`–`6` for Bitcoin).

## Reporting a Vulnerability

Please **do not** open public GitHub issues for suspected security vulnerabilities. Report vulnerabilities privately via GitHub Security Advisories on the [wallet-central](https://github.com/dhlyf666666/wallet-central/security) repository with affected module(s), reproduction steps, and potential impact assessment.
