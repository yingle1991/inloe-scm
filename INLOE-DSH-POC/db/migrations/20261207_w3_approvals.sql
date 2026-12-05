-- W3-G1 审批待办查询：任务创建人与待办游标索引
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'created_by'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN created_by VARCHAR(64) NULL AFTER client_request_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task_approval' AND INDEX_NAME = 'idx_gw_approval_pending_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE gw_task_approval ADD KEY idx_gw_approval_pending_time (status, requested_at, approval_id)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
