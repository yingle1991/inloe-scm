-- W3-F1 任务列表与审计查询索引
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND INDEX_NAME = 'idx_task_creator_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_task ADD KEY idx_task_creator_time (tenant_id, created_by, created_at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND INDEX_NAME = 'idx_task_project_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_task ADD KEY idx_task_project_time (tenant_id, project_id, created_at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'sys_audit_log' AND INDEX_NAME = 'idx_audit_action_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE sys_audit_log ADD KEY idx_audit_action_time (tenant_id, action, at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'sys_audit_log' AND INDEX_NAME = 'idx_audit_object_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE sys_audit_log ADD KEY idx_audit_object_time (tenant_id, object, at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
