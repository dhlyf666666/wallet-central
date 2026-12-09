# Contributing to Wallet Central

Thank you for your interest in contributing to Wallet Central. This guide outlines the development workflow, coding conventions, and verification steps required for pull requests.

## Prerequisites

- **JDK 21** (for `wallet-central`) and **JDK 17** (for `wallet-central-admin`)
- **Apache Maven 3.9+**
- **Node.js 18+ / 22+** (for `wallet-central-admin-vue`)
- **MySQL 8.0+**, **Redis 6.2+**, and **Apache Kafka 3.5+**

## Adding a New Blockchain Module

Each blockchain runs as an isolated Spring Boot worker module depending on `wallet-service`. To add support for a new chain:

1. Create a Maven sub-module `wallet-<chain>` under the root `pom.xml`.
2. Add the chain identifier to `com.dhlyf.walletmodel.common.Chain` and register it in `manage_init.sql` (`coin` table) and `wallet_menu_dict.sql` (`sys_dict_data` for `chain`).
3. Implement the core SPI interfaces in `wallet-<chain>`:
   - `ChainService` — block height query, native/token balance query, gas estimation, and raw transaction broadcasting.
   - `RedisKey` & `Topic` — chain-namespaced Redis keys and Kafka topic names (`<chain>_block_number`, `<chain>_tx`, `<chain>_deposit`).
   - `ChainTopicConsumerService` — block parsing (`Topic_BLOCK_NUMBER`) and transaction receipt filtering (`Topic_TX`).
4. Add the corresponding `SLIP-0044` HD derivation mapping in `HdWalletDeriver` and offline signing / multi-sig handler `/sign/<chain>` in `wallet-cold` (never persist or transmit private keys outside `wallet-cold`).

## Code & Testing Standards

- **No Hardcoded Endpoints or Secrets**: All RPC URLs, proxy settings, keys, and webhook endpoints must be externalized via Spring `@Value` or `@ConfigurationProperties`.
- **Idempotency & Decimal Precision**: Use `BigDecimal` with explicit scale and `RoundingMode` for all token/wei conversions. Ensure deposit consumers remain idempotent via the unique `deposit.hash` constraint.
- **Verification Before Submitting a PR**:
  ```bash
  # 1. Compile all modules and run unit tests
  mvn clean test install

  # 2. Run the end-to-end closed-loop integration check (with MySQL, Redis, Kafka running)
  ./start-closed-loop.sh
  ./verify-closed-loop.sh
  ```

## Pull Request Process

1. Fork the repository and create a feature branch from `main` (`feat/<chain-or-topic>` or `fix/<issue>`).
2. Keep commits focused and use Conventional Commit prefixes (`feat:`, `fix:`, `docs:`, `refactor:`, `test:`).
3. Update documentation under `docs/` whenever configuration properties, database schemas, or Hook SPI payloads change.
