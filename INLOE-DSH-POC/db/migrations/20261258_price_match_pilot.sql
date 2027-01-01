-- 价格匹配试点（投标侧桥架单品类）迁移号合并前与 issuer 撞号一并协调
CREATE TABLE IF NOT EXISTS pm_price_library_version (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,
  name VARCHAR(200) NOT NULL, version_no VARCHAR(50) NOT NULL, item_count INT NOT NULL DEFAULT 0,
  created_by VARCHAR(64), created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_pm_lib (tenant_id, name, version_no)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pm_price_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, version_id BIGINT NOT NULL, code VARCHAR(64),
  name VARCHAR(300) NOT NULL, spec_text VARCHAR(500), unit VARCHAR(32),
  price_ex_tax DECIMAL(14,4) NOT NULL, tax_rate DECIMAL(6,4) NOT NULL DEFAULT 0.13,
  source_row INT, KEY idx_pm_item_ver (version_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pm_quote_project (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL, name VARCHAR(200) NOT NULL,
  library_version_id BIGINT, line_count INT NOT NULL DEFAULT 0, created_by VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pm_quote_line (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, project_id BIGINT NOT NULL, category VARCHAR(100),
  name VARCHAR(300) NOT NULL, spec_text VARCHAR(1000), unit VARCHAR(32), quantity DECIMAL(14,3),
  source_sheet VARCHAR(100), source_row INT, match_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
  match_reason VARCHAR(500), confirmed_item_id BIGINT, confirmed_price_ex_tax DECIMAL(14,4),
  confirmed_by VARCHAR(64), confirmed_at DATETIME,
  KEY idx_pm_line_proj (project_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pm_match_candidate (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, line_id BIGINT NOT NULL, price_item_id BIGINT NOT NULL,
  level VARCHAR(8) NOT NULL, price_ex_tax DECIMAL(14,4) NOT NULL, tax_rate DECIMAL(6,4),
  thickness DECIMAL(6,2), mapping_reason VARCHAR(500), confidence DECIMAL(4,2),
  cover_item_id BIGINT, cover_price_ex_tax DECIMAL(14,4), note VARCHAR(300),
  KEY idx_pm_cand_line (line_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pm_match_event (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, line_id BIGINT NOT NULL, action VARCHAR(32) NOT NULL,
  actor VARCHAR(64) NOT NULL, reason VARCHAR(500), candidate_snapshot TEXT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_pm_event_line (line_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pm_export_record (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, project_id BIGINT NOT NULL, file_hash VARCHAR(64),
  confirmed_count INT, blank_count INT, exported_by VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
