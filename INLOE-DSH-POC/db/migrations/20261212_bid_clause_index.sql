-- B2 归口索引：bid_clause 补主题命中说明与索引时间
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
-- 十类归口写 category；双维索引写 theme + theme_rule（命中的主题锚点，供人工复核）。

SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_clause' AND COLUMN_NAME = 'theme_rule'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_clause ADD COLUMN theme_rule VARCHAR(512) NULL COMMENT ''主题命中锚点与交叉线索'' AFTER keywords',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_clause' AND COLUMN_NAME = 'indexed_at'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_clause ADD COLUMN indexed_at DATETIME(3) NULL COMMENT ''主题索引回写时间'' AFTER rule_ref',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
