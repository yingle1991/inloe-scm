-- 供应商事前审核合并：bid_finding 复用统一结论表，补严重度与修改建议；不再新建审核条款表
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'severity'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_finding ADD COLUMN severity VARCHAR(16) NOT NULL DEFAULT ''MEDIUM'' COMMENT ''BLOCKER/HIGH/MEDIUM/LOW'' AFTER verdict',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'suggestion'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_finding ADD COLUMN suggestion VARCHAR(1024) NULL COMMENT ''修改建议'' AFTER severity',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND INDEX_NAME = 'idx_finding_severity'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_finding ADD KEY idx_finding_severity (tenant_id, project_id, severity)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
