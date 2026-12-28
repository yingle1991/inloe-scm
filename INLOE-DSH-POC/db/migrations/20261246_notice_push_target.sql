-- 公开公示资讯多目标增量推送：
-- 1) 新增推送目标表，一个目标一个外部文档端点，启用状态独立控制
-- 2) 旧单行配置 inloe_notice_push_config(id=1) 迁移为默认目标 id=1
-- 3) 推送记录增加 target_id 维度，唯一键升级为 (target_id, article_id, label_key)
--    旧记录默认归属 target_id=1，每个目标独立维护增量指纹与成功/失败状态

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_notice_push_target (
  id           BIGINT        NOT NULL AUTO_INCREMENT,
  name         VARCHAR(128)  NOT NULL COMMENT '推送目标名称',
  endpoint_url VARCHAR(512)  NOT NULL COMMENT '外部文档推送端点 URL（PUT documents/bulk）',
  enabled      TINYINT(1)    NOT NULL DEFAULT 1 COMMENT '是否参与默认推送/全部推送',
  created_by   VARCHAR(128)  NOT NULL DEFAULT '' COMMENT '创建人',
  updated_by   VARCHAR(128)  NOT NULL DEFAULT '' COMMENT '最近修改人',
  created_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_notice_push_target_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='公开公示资讯推送目标';

INSERT IGNORE INTO inloe_notice_push_target
  (id, name, endpoint_url, enabled, created_by, updated_by, created_at, updated_at)
SELECT 1, '默认推送目标', endpoint_url, 1, updated_by, updated_by, created_at, updated_at
FROM inloe_notice_push_config
WHERE id = 1 AND endpoint_url IS NOT NULL AND TRIM(endpoint_url) <> '';

SET @push_col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'inloe_notice_article_push'
    AND COLUMN_NAME = 'target_id'
);
SET @push_sql := IF(@push_col_exists = 0,
  'ALTER TABLE inloe_notice_article_push ADD COLUMN target_id BIGINT NOT NULL DEFAULT 1 AFTER id',
  'SELECT 1');
PREPARE push_stmt FROM @push_sql;
EXECUTE push_stmt;
DEALLOCATE PREPARE push_stmt;

SET @old_uk_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'inloe_notice_article_push'
    AND INDEX_NAME = 'uk_notice_push_article_label'
);
SET @push_sql := IF(@old_uk_exists > 0,
  'ALTER TABLE inloe_notice_article_push DROP INDEX uk_notice_push_article_label',
  'SELECT 1');
PREPARE push_stmt FROM @push_sql;
EXECUTE push_stmt;
DEALLOCATE PREPARE push_stmt;

SET @new_uk_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'inloe_notice_article_push'
    AND INDEX_NAME = 'uk_notice_push_target_article_label'
);
SET @push_sql := IF(@new_uk_exists = 0,
  'ALTER TABLE inloe_notice_article_push ADD UNIQUE KEY uk_notice_push_target_article_label (target_id, article_id, label_key)',
  'SELECT 1');
PREPARE push_stmt FROM @push_sql;
EXECUTE push_stmt;
DEALLOCATE PREPARE push_stmt;

SET @target_idx_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'inloe_notice_article_push'
    AND INDEX_NAME = 'idx_notice_push_target_status'
);
SET @push_sql := IF(@target_idx_exists = 0,
  'ALTER TABLE inloe_notice_article_push ADD KEY idx_notice_push_target_status (target_id, status)',
  'SELECT 1');
PREPARE push_stmt FROM @push_sql;
EXECUTE push_stmt;
DEALLOCATE PREPARE push_stmt;
