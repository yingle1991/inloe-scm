-- W4-A6 询价清单按价格区间适用（MySQL 8.0，可重复执行）
-- 金额单位为元（不含税）：最高限价优先，其次预算，最后报价合计。
-- 区间左闭右开：min_amount <= 金额 < max_amount；留空表示无下限/上限。

SET NAMES utf8mb4;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_annotation_profile'
    AND COLUMN_NAME = 'min_amount'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_annotation_profile ADD COLUMN min_amount DECIMAL(18,2) NULL COMMENT ''适用金额下限（元，不含税，含）'' AFTER is_default',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_annotation_profile'
    AND COLUMN_NAME = 'max_amount'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_annotation_profile ADD COLUMN max_amount DECIMAL(18,2) NULL COMMENT ''适用金额上限（元，不含税，不含）'' AFTER min_amount',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS bid_annotation_project_binding (
  tenant_id  CHAR(26)    NOT NULL,
  project_id CHAR(26)    NOT NULL,
  profile_id CHAR(26)    NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, project_id),
  KEY idx_annotation_project_binding_profile (profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='项目指定标注清单（项目指定 > 企业区间清单 > 默认清单）';
