-- 行业方案数字员工 Skills 维护：内置技能来自 gateway/solutions/**/skills/*.json，
-- 本表只保存租户级覆盖层（编辑/停用）与自定义技能；内置技能恢复默认时删除对应覆盖行。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_solution_skill (
  id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  tenant_id        VARCHAR(26)  NOT NULL COMMENT '租户 ID',
  template_id      VARCHAR(64)  NOT NULL COMMENT '行业方案 template_id',
  skill_id         VARCHAR(128) NOT NULL COMMENT '技能标识（内置为原 skill_id，自定义为调用名）',
  dsh_name         VARCHAR(64)  NOT NULL COMMENT 'DSH 可调用技能名（kebab-case）',
  name             VARCHAR(128) NOT NULL COMMENT '显示名称',
  description      VARCHAR(1000) NOT NULL COMMENT '技能说明',
  instructions     MEDIUMTEXT   NULL COMMENT '技能指令正文（Markdown）',
  failure_message  VARCHAR(500) NULL COMMENT '信息不足时的提示',
  enabled          TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否启用（停用后不注入技能目录）',
  builtin          TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '1 内置技能覆盖行 / 0 自定义技能',
  created_by       VARCHAR(64)  NULL,
  updated_by       VARCHAR(64)  NULL,
  created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_solution_skill_id (tenant_id, template_id, skill_id),
  UNIQUE KEY uk_solution_skill_dsh (tenant_id, template_id, dsh_name),
  KEY idx_solution_skill_tenant (tenant_id, template_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='行业方案数字员工 Skills 维护覆盖层与自定义技能';
