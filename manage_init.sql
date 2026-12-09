CREATE TABLE IF NOT EXISTS `account` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `coin_id` bigint(20) NOT NULL COMMENT '币种ID',
    `coin_name` varchar(255) DEFAULT '' COMMENT '币种名称',
    `address` varchar(255) NOT NULL COMMENT '账户地址',
    `balance` decimal(36,18) NOT NULL DEFAULT '0.000000000000000000' COMMENT '账户余额',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_coin_addr` (`coin_id`, `address`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='钱包账户表';

CREATE TABLE IF NOT EXISTS `account_transaction` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `account_id` bigint(20) NOT NULL COMMENT '账户ID',
    `coin_id` bigint(20) DEFAULT NULL COMMENT '币种ID',
    `coin_name` varchar(255) DEFAULT '' COMMENT '币种名称',
    `ref_id` bigint(20) NOT NULL COMMENT '参考ID，用于关联其他记录或外部数据',
    `type` varchar(50) NOT NULL COMMENT '交易类型',
    `from_address` varchar(255) NOT NULL COMMENT '转出地址',
    `to_address` varchar(255) NOT NULL COMMENT '接收地址',
    `amount` decimal(36,18) NOT NULL COMMENT '交易金额',
    `real_amount` decimal(36,18) NOT NULL COMMENT '实际到账金额',
    `fee` decimal(36,18) NOT NULL COMMENT '交易手续费',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='账户流水表';

CREATE TABLE IF NOT EXISTS `address` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT 'id',
    `address` varchar(255) NOT NULL COMMENT '链上公开地址',
    `hd_path` varchar(128) NOT NULL DEFAULT '' COMMENT 'BIP-44 / SLIP-0010 HD 派生路径标识（私钥永不入库，仅驻留冷钱包 Keystore V3）',
    `key_fingerprint` varchar(64) NOT NULL DEFAULT '' COMMENT '公钥 SHA-256 指纹',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_chain_address` (`chain_type`, `address`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='充值地址表（零私钥存储）';

CREATE TABLE IF NOT EXISTS `coin` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT 'id',
    `address` varchar(255) NOT NULL COMMENT '合约地址（主链币为0）',
    `coin_name` varchar(255) NOT NULL COMMENT '币种名称',
    `coin_decimals` int(11) NOT NULL COMMENT '币种精度',
    `coin_confirm` int(11) NOT NULL COMMENT '币种确认数',
    `min_collect_amount` decimal(36,18) NOT NULL DEFAULT '0.000000000000000000' COMMENT '最小归集数量',
    `type` varchar(255) NOT NULL DEFAULT '' COMMENT '币种类型：main / token',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='币种信息表';

CREATE TABLE IF NOT EXISTS `collect` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `coin_id` bigint(20) DEFAULT NULL COMMENT '币种ID',
    `coin_name` varchar(255) DEFAULT '' COMMENT '币种名称',
    `transaction_id` bigint(20) NOT NULL COMMENT '流水ID',
    `type` varchar(255) NOT NULL COMMENT '归集类型',
    `contract_address` varchar(255) NOT NULL COMMENT '合约地址',
    `collect_from_address` varchar(255) NOT NULL COMMENT '归集来源地址',
    `collect_to_address` varchar(255) NOT NULL COMMENT '归集目的地址',
    `collect_amount` decimal(36,18) NOT NULL COMMENT '归集金额',
    `collect_hash` varchar(255) NOT NULL COMMENT '归集交易哈希',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='资金归集表';

CREATE TABLE IF NOT EXISTS `deposit` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT 'id',
    `coin_id` bigint(20) DEFAULT NULL COMMENT '币种ID',
    `symbol` varchar(255) NOT NULL COMMENT '币种符号',
    `transaction_type` int(11) NOT NULL COMMENT '交易类型：0-主链币交易，1-代币交易',
    `from_address` varchar(255) NOT NULL COMMENT '转出地址',
    `to_address` varchar(255) NOT NULL COMMENT '转入地址',
    `amount` decimal(36,18) NOT NULL COMMENT '金额',
    `contract` varchar(255) DEFAULT NULL COMMENT '合约地址',
    `hash` varchar(255) NOT NULL COMMENT '交易哈希',
    `block_number` bigint(20) NOT NULL COMMENT '区块号',
    `status` int(11) NOT NULL COMMENT '状态',
    `is_collect` int(11) NOT NULL COMMENT '是否归集：0-未归集，1-已归集',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_deposit_tx_receiver` (`chain_type`(32), `hash`(128), `to_address`(128), `contract`(128))
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='存款信息表';

CREATE TABLE IF NOT EXISTS `fee_transfer` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `account_id` bigint(20) DEFAULT NULL COMMENT '账户ID',
    `from_address` varchar(255) NOT NULL COMMENT '转账来源地址',
    `to_address` varchar(255) NOT NULL COMMENT '转账目标地址',
    `amount` decimal(36,18) NOT NULL COMMENT '转账金额',
    `txid` varchar(255) NOT NULL COMMENT '交易ID',
    `status` int(11) NOT NULL COMMENT '状态',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='转账费用表';

CREATE TABLE IF NOT EXISTS `notify` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT 'id',
    `application_type` varchar(255) NOT NULL COMMENT 'Application Type',
    `params` text COMMENT 'Parameters',
    `url` varchar(255) NOT NULL COMMENT 'Notification Target URL',
    `status` int(11) NOT NULL COMMENT 'Status: 0 - Notification, 1 - Success, 2 - Exception, 3 - Exception Terminated',
    `error_count` int(11) NOT NULL DEFAULT '0' COMMENT 'Error Count',
    `message` text COMMENT 'Result or Error Message',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Creation Time',
    `mtime` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Last Modification Time',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='Notification Information Table';

CREATE TABLE IF NOT EXISTS `withdraw` (
    `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT 'id',
    `coin_name` varchar(255) DEFAULT '' COMMENT '币种名称',
    `transaction_type` int(11) NOT NULL COMMENT '交易类型：0-主链币交易，1-代币交易',
    `biz_id` bigint(20) DEFAULT NULL COMMENT '上游业务单ID',
    `address` varchar(255) NOT NULL COMMENT '提现地址',
    `amount` decimal(36,18) NOT NULL COMMENT '提现金额',
    `contract` varchar(255) DEFAULT NULL COMMENT '合约地址',
    `hash` varchar(255) DEFAULT NULL COMMENT '交易哈希',
    `status` int(11) NOT NULL COMMENT '状态：0-已入库，1-上链中，2-已上链，3-已回推，4-待撤销，5-已撤销，6-余额不足',
    `chain_type` varchar(255) DEFAULT '' COMMENT '主链类型',
    `ref_wallet_id` bigint(20) DEFAULT NULL COMMENT '关联钱包ID',
    `ctime` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `mtime` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=1 DEFAULT CHARSET=utf8mb4 COMMENT='提现信息表';

-- 初始化全部 18 条主流公链的主链币配置，确保开箱即可处理主链币充值、归集与提现
INSERT INTO `coin` (`id`, `address`, `coin_name`, `coin_decimals`, `coin_confirm`, `min_collect_amount`, `type`, `chain_type`)
VALUES
    (1,  '0', 'ETH',   18, 12,  0.050000000000000000, 'main', 'ETH'),
    (2,  '0', 'BNB',   18, 15,  0.050000000000000000, 'main', 'BNB'),
    (3,  '0', 'TRX',    6, 19, 10.000000000000000000, 'main', 'TRX'),
    (4,  '0', 'BTC',    8,  3,  0.001000000000000000, 'main', 'BTC'),
    (5,  '0', 'FIL',   18, 30,  0.500000000000000000, 'main', 'FIL'),
    (6,  '0', 'ALEO',   6, 10,  1.000000000000000000, 'main', 'ALEO'),
    (7,  '0', 'SOL',    9, 32,  0.100000000000000000, 'main', 'SOL'),
    (8,  '0', 'SUI',    9,  5,  1.000000000000000000, 'main', 'SUI'),
    (9,  '0', 'APT',    8,  2,  0.500000000000000000, 'main', 'APT'),
    (10, '0', 'TON',    9,  3,  1.000000000000000000, 'main', 'TON'),
    (11, '0', 'XRP',    6,  1,  5.000000000000000000, 'main', 'XRP'),
    (12, '0', 'LTC',    8,  6,  0.050000000000000000, 'main', 'LTC'),
    (13, '0', 'DOGE',   8, 20, 20.000000000000000000, 'main', 'DOGE'),
    (14, '0', 'POL',   18, 64,  5.000000000000000000, 'main', 'POLYGON'),
    (15, '0', 'ETH',   18, 12,  0.010000000000000000, 'main', 'ARB'),
    (16, '0', 'ETH',   18, 12,  0.010000000000000000, 'main', 'OP'),
    (17, '0', 'ETH',   18, 12,  0.010000000000000000, 'main', 'BASE'),
    (18, '0', 'AVAX',  18, 12,  0.200000000000000000, 'main', 'AVAX')
ON DUPLICATE KEY UPDATE
    `coin_name` = VALUES(`coin_name`),
    `coin_decimals` = VALUES(`coin_decimals`),
    `chain_type` = VALUES(`chain_type`);
