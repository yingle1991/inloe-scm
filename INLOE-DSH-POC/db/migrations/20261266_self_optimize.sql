-- 价格匹配自主优化闭环 v1（看板#72）：优化信号 + 同义词提案
-- 只灌 inloe-test；服务启动 ensureTables 兜底建表。红线：只改品名词映射，不碰价格/硬属性。
CREATE TABLE IF NOT EXISTS kb_opt_signal (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  signal_type VARCHAR(32) NOT NULL COMMENT 'NO_SOURCE/UNMATCHED/WEAK_CANDIDATE/INGEST_EDIT/ALIAS_CONFIRM/ALIAS_REJECT/PRESET_INGEST',
  category VARCHAR(64),
  name VARCHAR(255),
  spec_text VARCHAR(512),
  source_ref VARCHAR(128),
  detail VARCHAR(512),
  dedupe_key VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_kb_opt_signal (tenant_id, dedupe_key),
  KEY idx_kb_opt_signal_type (tenant_id, signal_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_opt_proposal (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  alias_word VARCHAR(128) NOT NULL COMMENT '异写词',
  target_word VARCHAR(128) NOT NULL COMMENT '标准词',
  category VARCHAR(64),
  score DOUBLE NOT NULL,
  similarity DOUBLE NOT NULL,
  spec_consistency DOUBLE NOT NULL,
  occurrences INT NOT NULL DEFAULT 1,
  risk VARCHAR(16) NOT NULL COMMENT 'LOW/MEDIUM/HIGH',
  status VARCHAR(24) NOT NULL COMMENT 'AUTO_APPLIED/PENDING/CONFIRMED/REJECTED/ROLLED_BACK',
  evidence VARCHAR(1024),
  ontology_version VARCHAR(64),
  created_by VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  decided_by VARCHAR(64),
  decided_at DATETIME,
  UNIQUE KEY uk_kb_opt_proposal (tenant_id, alias_word, target_word),
  KEY idx_kb_opt_proposal_status (tenant_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
