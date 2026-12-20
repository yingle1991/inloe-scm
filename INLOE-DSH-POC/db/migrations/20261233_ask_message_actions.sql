-- 问数回答受控跳转动作：保存服务端按白名单与权限解析后的按钮动作（非模型原始输出）。
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ask_message' AND COLUMN_NAME = 'actions_json'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE ask_message ADD COLUMN actions_json JSON NULL COMMENT ''受控白名单跳转动作'' AFTER limits_json',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
