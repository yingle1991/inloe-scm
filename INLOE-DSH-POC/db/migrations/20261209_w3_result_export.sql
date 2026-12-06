-- W3-F3 结果导出：记录结果 schema 主版本，供 X-Result-Schema-Version 响应头输出
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'result_schema_version'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_task ADD COLUMN result_schema_version INT NOT NULL DEFAULT 1 COMMENT ''结果 schema 主版本'' AFTER result_json',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
