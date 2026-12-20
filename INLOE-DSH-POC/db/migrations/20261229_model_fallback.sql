-- 模型备用服务商（X1）：主模型上游长思考中断/不可用时，网关切换备用服务商 + 其默认模型续跑。
-- 同一租户最多一个备用服务商；is_fallback 仅表示“备用候选”，启用状态仍由 enabled 控制。
SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inloe_model_provider' AND COLUMN_NAME = 'is_fallback'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE inloe_model_provider ADD COLUMN is_fallback TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''是否备用服务商'' AFTER is_default',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inloe_model_provider'
    AND INDEX_NAME = 'idx_model_provider_fallback'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE inloe_model_provider ADD KEY idx_model_provider_fallback (tenant_id, is_fallback, enabled)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
