-- 价格知识库 P0+P1（看板#49，ALLAN 2026-12-31 拍板）
-- 四表：标准物料/价格观测(永不覆盖)/别名映射/入库批次(+暂存行差异预览)
-- 时效12个月过期提醒、过期价标示可用；试点期库管理员=ADMIN；经办只看自己清单
CREATE TABLE IF NOT EXISTS kb_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,
  category VARCHAR(64) NOT NULL, name VARCHAR(300) NOT NULL, spec_text VARCHAR(1000),
  material VARCHAR(64), brand VARCHAR(128), unit VARCHAR(32),
  spec_json TEXT, dedupe_key VARCHAR(64) NOT NULL,
  created_by VARCHAR(64), created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_kb_item (tenant_id, dedupe_key),
  KEY idx_kb_item_cat (tenant_id, category)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_price (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,
  kb_item_id BIGINT NOT NULL, supplier VARCHAR(200),
  price_ex_tax DECIMAL(14,4) NOT NULL, tax_rate DECIMAL(6,4) NOT NULL DEFAULT 0.13,
  source_type VARCHAR(32) NOT NULL DEFAULT 'CONTRACT',
  source_ref VARCHAR(200), source_file_hash VARCHAR(64), source_row INT,
  contract_date DATE, date_missing TINYINT NOT NULL DEFAULT 0,
  status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
  ingest_id BIGINT, created_by VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_kb_price_ref (tenant_id, source_ref),
  KEY idx_kb_price_item (kb_item_id, status)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_alias (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,
  alias_name VARCHAR(300) NOT NULL, alias_spec VARCHAR(1000),
  alias_key VARCHAR(64) NOT NULL, kb_item_id BIGINT,
  confirm_count INT NOT NULL DEFAULT 0, reject_count INT NOT NULL DEFAULT 0,
  last_reason VARCHAR(500), updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
    ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_kb_alias (tenant_id, alias_key, kb_item_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_ingest (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,
  file_name VARCHAR(300), file_hash VARCHAR(64) NOT NULL,
  source_type VARCHAR(32) NOT NULL DEFAULT 'CONTRACT',
  supplier VARCHAR(200), contract_date DATE,
  status VARCHAR(32) NOT NULL DEFAULT 'PREVIEW',
  total_rows INT NOT NULL DEFAULT 0, new_item_count INT NOT NULL DEFAULT 0,
  new_price_count INT NOT NULL DEFAULT 0, duplicate_count INT NOT NULL DEFAULT 0,
  conflict_count INT NOT NULL DEFAULT 0, anomaly_count INT NOT NULL DEFAULT 0,
  ocr_pending_count INT NOT NULL DEFAULT 0,
  created_by VARCHAR(64), created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  published_by VARCHAR(64), published_at DATETIME,
  UNIQUE KEY uk_kb_ingest_hash (tenant_id, file_hash)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_ingest_row (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, ingest_id BIGINT NOT NULL,
  row_no INT, category VARCHAR(64), name VARCHAR(300), spec_text VARCHAR(1000),
  brand VARCHAR(128), unit VARCHAR(32), quantity DECIMAL(14,3),
  price_ex_tax DECIMAL(14,4), tax_rate DECIMAL(6,4) NOT NULL DEFAULT 0.13,
  amount DECIMAL(16,2), supplier VARCHAR(200),
  classify VARCHAR(32) NOT NULL, anomaly_reason VARCHAR(500),
  matched_kb_item_id BIGINT, status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
  raw_text TEXT, KEY idx_kb_ingest_row (ingest_id, classify)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- 既有试点表扩展：项目记知识库快照；候选可引用知识库价格观测
ALTER TABLE pm_quote_project ADD COLUMN kb_snapshot VARCHAR(64) NULL;
ALTER TABLE pm_quote_project ADD COLUMN source_mode VARCHAR(16) NOT NULL DEFAULT 'LIBRARY';
ALTER TABLE pm_quote_line ADD COLUMN confirmed_kb_price_id BIGINT NULL;
ALTER TABLE pm_match_candidate MODIFY price_item_id BIGINT NULL;
ALTER TABLE pm_match_candidate ADD COLUMN kb_price_id BIGINT NULL;
ALTER TABLE pm_match_candidate ADD COLUMN kb_item_id BIGINT NULL;
ALTER TABLE pm_match_candidate ADD COLUMN supplier VARCHAR(200) NULL;
ALTER TABLE pm_match_candidate ADD COLUMN price_label VARCHAR(200) NULL;
ALTER TABLE pm_match_candidate ADD COLUMN alias_confirm_count INT NOT NULL DEFAULT 0;
