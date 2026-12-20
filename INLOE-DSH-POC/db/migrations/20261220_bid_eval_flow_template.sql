-- 标书评标流程模板画布：租户级模板（固定五阶段骨架 + 九数字员工启停/单步超时/评分项上限快照）
CREATE TABLE IF NOT EXISTS bid_eval_flow_template (
  template_id     VARCHAR(26)  NOT NULL COMMENT '模板 ID（自定义为 tpl_ 前缀 26 位；default 为内置虚拟模板不出库）',
  tenant_id       VARCHAR(26)  NOT NULL,
  name            VARCHAR(120) NOT NULL COMMENT '模板名称',
  description     VARCHAR(500) NULL COMMENT '模板说明',
  config_json     JSON         NOT NULL COMMENT '模板配置快照：{maxItems, steps:{profile:{enabled,timeoutSeconds}}}',
  created_by      VARCHAR(64)  NULL,
  created_by_name VARCHAR(128) NULL,
  updated_by      VARCHAR(64)  NULL,
  updated_by_name VARCHAR(128) NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, template_id),
  KEY idx_flow_tpl_updated (tenant_id, updated_at)
) COMMENT '标书评标流程模板';
