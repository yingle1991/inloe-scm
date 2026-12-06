-- W3-G2 审批超时：在任务上记录审批截止时间
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'approval_timeout_at'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN approval_timeout_at DATETIME(3) NULL AFTER timeout_at',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
