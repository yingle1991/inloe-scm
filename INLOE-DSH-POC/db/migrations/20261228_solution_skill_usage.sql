-- 数字员工 Skills 使用观测：统计 DSH 成功加载（skill 工具调用）次数与最近使用信息。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_solution_skill_usage (
  id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  tenant_id          VARCHAR(26)  NOT NULL COMMENT '租户 ID',
  template_id        VARCHAR(64)  NOT NULL COMMENT '方案/数字员工模板 ID',
  skill_id           VARCHAR(64)  NOT NULL COMMENT 'DSH 技能调用名（dshName）',
  usage_count        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '累计成功加载次数',
  last_used_at       DATETIME(3)  NOT NULL COMMENT '最近加载时间',
  last_task_id       VARCHAR(64)  NULL COMMENT '最近加载所在任务 ID',
  last_agent_profile VARCHAR(64)  NULL COMMENT '最近加载所在数字员工',
  PRIMARY KEY (id),
  UNIQUE KEY uk_solution_skill_usage (tenant_id, template_id, skill_id),
  KEY idx_solution_skill_usage_tenant (tenant_id, template_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数字员工 Skills 使用观测统计';
