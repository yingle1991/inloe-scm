-- W4-A1 企业标注清单（MySQL 8.0，可重复执行）
-- 草稿编辑 bid_annotation_item；发布时冻结为 bid_annotation_version.snapshot_json。
-- 任务侧记录所用清单版本，便于追溯与评测。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS bid_annotation_profile (
  profile_id         CHAR(26)     NOT NULL,
  tenant_id          CHAR(26)     NOT NULL COMMENT 'GROUP 级固定为集团租户',
  name               VARCHAR(128) NOT NULL,
  scope_level        VARCHAR(16)  NOT NULL COMMENT 'GROUP/ENTERPRISE',
  description        VARCHAR(512) NULL,
  status             VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/INACTIVE',
  is_default         TINYINT(1)   NOT NULL DEFAULT 0,
  current_version_id CHAR(26)     NULL,
  created_by         VARCHAR(64)  NOT NULL,
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (profile_id),
  UNIQUE KEY uk_annotation_profile_name (tenant_id, name),
  KEY idx_annotation_profile_scope (tenant_id, scope_level, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='企业标注清单';

CREATE TABLE IF NOT EXISTS bid_annotation_version (
  version_id     CHAR(26)     NOT NULL,
  profile_id     CHAR(26)     NOT NULL,
  version_no     INT          NOT NULL,
  status         VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/REVIEWING/PUBLISHED/RETIRED',
  snapshot_json  LONGTEXT     NULL COMMENT '发布时冻结的条目快照',
  item_count     INT          NOT NULL DEFAULT 0,
  change_note    VARCHAR(512) NULL,
  submitted_by   VARCHAR(64)  NULL,
  submitted_at   DATETIME(3)  NULL,
  reviewed_by    VARCHAR(64)  NULL,
  reviewed_at    DATETIME(3)  NULL,
  review_comment VARCHAR(512) NULL,
  published_by   VARCHAR(64)  NULL,
  published_at   DATETIME(3)  NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (version_id),
  UNIQUE KEY uk_annotation_version_no (profile_id, version_no),
  KEY idx_annotation_version_status (profile_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='企业标注清单版本';

CREATE TABLE IF NOT EXISTS bid_annotation_item (
  item_id     CHAR(26)     NOT NULL,
  profile_id  CHAR(26)     NOT NULL,
  group_name  VARCHAR(64)  NOT NULL,
  clause_ref  VARCHAR(64)  NULL,
  content     VARCHAR(2000) NOT NULL,
  consequence VARCHAR(128) NULL,
  keywords    VARCHAR(512) NULL COMMENT '逗号分隔的辅助匹配词',
  enabled     TINYINT(1)   NOT NULL DEFAULT 1,
  sort_order  INT          NOT NULL DEFAULT 0,
  updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (item_id),
  KEY idx_annotation_item_profile (profile_id, group_name, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='企业标注条目（草稿）';

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'checklist_profile_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_task ADD COLUMN checklist_profile_id CHAR(26) NULL COMMENT ''本任务使用的标注清单'' AFTER result_json',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'checklist_version'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_task ADD COLUMN checklist_version INT NULL COMMENT ''本任务使用的清单版本号'' AFTER checklist_profile_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
