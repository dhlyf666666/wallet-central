# Security Policy

## Scope

Wallet Central manages cryptographic keys, transaction signing, and deposit/withdrawal clearing workflows. Security issues affecting key custody, signature verification, replay protection, or transaction accounting are treated with the highest priority.

## Production Security Baseline

Before deploying Wallet Central with real assets, operators **must** adhere to the following controls:

1. **Rotate All Default Credentials & Keys**
   - Generate fresh RSA-2048 keypairs (`REQUEST_PRIVATE_KEY` / `REQUEST_PUBLIC_KEY` and `COOL_PRIVATE_KEY` / `COOL_PUBLIC_KEY`) and a unique `REQUEST_MD5_SIGN_KEY`.
   - Replace the default `wallet.hook.secret` with a high-entropy 256-bit secret shared only between Wallet Central and your upstream finance service.
   - Never use the built-in development `cold.master-secret` or Anvil/Hardhat test wallet keys in staging or production environments.

2. **Isolate the Cold Wallet Signer (`wallet-cold`)**
   - Deploy `wallet-cold` inside a restricted internal subnet or dedicated HSM/signing enclave reachable **only** by authorized hot-wallet worker IPs.
   - Do not persist `cold.master-secret` in configuration files on disk. Leave it unset at startup and inject it into memory via `POST /cold/vault/unlock` over an internal operator channel.
   - Disable or strip `/mock-finance/*` and `/mock-evm-rpc/*` endpoints in production profiles.

3. **Blockchain Confirmation Finality**
   - Configure `wallet.confirm-blocks` per chain according to network reorganization risk (e.g., `12`–`32` blocks for Ethereum, `19`+ for TRON, `3`–`6` for Bitcoin). Setting `wallet.confirm-blocks=0` is strictly for local regression testing.

4. **Database & Transport Hardening**
   - Restrict MySQL and Redis network access via security groups and strong authentication.
   - Enforce TLS (`https://`) on all upstream `wallet.hook.*` webhook endpoints and verify HMAC-SHA256 signatures + timestamp freshness (`HookEnvelope.timestamp`) to prevent replay attacks.

## Reporting a Vulnerability

Please **do not** open public GitHub issues for suspected security vulnerabilities. Report vulnerabilities privately via GitHub Security Advisories on the [wallet-central](https://github.com/dhlyf666666/wallet-central/security) repository, including:

- Affected module(s) and commit hash
- Step-by-step reproduction or proof of concept
- Assessment of potential impact on funds or data integrity
