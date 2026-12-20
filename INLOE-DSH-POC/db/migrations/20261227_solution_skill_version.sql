-- 数字员工 Skills 版本历史：记录每次新增/编辑/删除/恢复默认/导入/恢复后的租户覆盖层与自定义技能快照。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_solution_skill_version (
  id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  tenant_id         VARCHAR(26)  NOT NULL COMMENT '租户 ID',
  template_id       VARCHAR(64)  NOT NULL COMMENT '方案/数字员工模板 ID',
  action            VARCHAR(32)  NOT NULL COMMENT 'create|update|delete|reset|import|restore',
  source_version_id BIGINT UNSIGNED NULL COMMENT '恢复操作的来源版本 ID',
  actor             VARCHAR(64)  NULL COMMENT '操作人',
  note              VARCHAR(255) NULL COMMENT '操作说明',
  snapshot          JSON         NOT NULL COMMENT '操作后的租户覆盖层与自定义技能快照',
  skill_count       INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '快照内技能条目数',
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_solution_skill_version_tenant (tenant_id, template_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数字员工 Skills 覆盖层版本历史';
