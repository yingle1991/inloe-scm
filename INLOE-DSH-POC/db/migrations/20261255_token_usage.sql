-- Token 计费统计：模型单价配置 + 用量明细（MySQL 8.0，可重复执行）
-- 单价单位：元 / 百万 token；用量按 input/output/cache_read/cache_write/reasoning 分列，
-- total_tokens = input + output + cache_read + cache_write，reasoning 仅统计不重复计价。
-- 费用在入账时按当时单价快照计算；未配置单价的记录 priced=0、estimated_cost=NULL。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_model_price (
  tenant_id                    VARCHAR(26)    NOT NULL COMMENT '租户 ID',
  provider_id                  VARCHAR(32)    NOT NULL COMMENT '模型服务商标识',
  model_name                   VARCHAR(128)   NOT NULL COMMENT '模型名称',
  input_price_per_million      DECIMAL(18,6)  NOT NULL DEFAULT 0.000000 COMMENT '输入 token 单价（元/百万 token）',
  output_price_per_million     DECIMAL(18,6)  NOT NULL DEFAULT 0.000000 COMMENT '输出 token 单价（元/百万 token）',
  cache_read_price_per_million DECIMAL(18,6)  NOT NULL DEFAULT 0.000000 COMMENT '缓存读取 token 单价（元/百万 token）',
  cache_write_price_per_million DECIMAL(18,6) NOT NULL DEFAULT 0.000000 COMMENT '缓存写入 token 单价（元/百万 token）',
  currency                     VARCHAR(8)     NOT NULL DEFAULT 'CNY' COMMENT '币种',
  created_by                   VARCHAR(64)    NOT NULL DEFAULT '' COMMENT '创建人',
  updated_by                   VARCHAR(64)    NOT NULL DEFAULT '' COMMENT '更新人',
  created_at                   DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at                   DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, provider_id, model_name),
  KEY idx_model_price_updated (tenant_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='模型 token 计费单价配置';

CREATE TABLE IF NOT EXISTS inloe_token_usage (
  usage_id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  tenant_id                 VARCHAR(26)     NOT NULL COMMENT '租户 ID',
  source                    VARCHAR(24)     NOT NULL COMMENT '来源：dsh_web/gateway_task/backend_job/auto_memory/model_test',
  billable                  TINYINT(1)      NOT NULL DEFAULT 1 COMMENT '是否计费：0 连通测试等不计费记录',
  user_id                   VARCHAR(64)     NULL COMMENT '用户 ID；系统任务可为空',
  username                  VARCHAR(64)     NOT NULL DEFAULT '' COMMENT '登录名快照',
  org_id                    VARCHAR(32)     NULL COMMENT '组织 ID 快照',
  project_id                VARCHAR(32)     NULL COMMENT '项目 ID 快照',
  task_id                   VARCHAR(64)     NULL COMMENT '网关任务 ID',
  session_id                VARCHAR(128)    NULL COMMENT 'DSH 会话 ID',
  agent_profile             VARCHAR(64)     NULL COMMENT '数字员工/智能体档案标识',
  provider_id               VARCHAR(32)     NOT NULL DEFAULT '' COMMENT '模型服务商标识',
  model_name                VARCHAR(128)    NOT NULL DEFAULT '' COMMENT '模型名称',
  input_tokens              INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '输入 token（非缓存）',
  output_tokens             INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '输出 token',
  cache_read_tokens         INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '缓存读取 token',
  cache_write_tokens        INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '缓存写入 token',
  reasoning_tokens          INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '思考 token（展示用，不重复计价）',
  total_tokens              INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '总 token = input + output + cache_read + cache_write',
  input_unit_price          DECIMAL(18,6)   NULL COMMENT '入账时输入单价快照（元/百万 token）',
  output_unit_price         DECIMAL(18,6)   NULL COMMENT '入账时输出单价快照（元/百万 token）',
  cache_read_unit_price     DECIMAL(18,6)   NULL COMMENT '入账时缓存读取单价快照（元/百万 token）',
  cache_write_unit_price    DECIMAL(18,6)   NULL COMMENT '入账时缓存写入单价快照（元/百万 token）',
  currency                  VARCHAR(8)      NOT NULL DEFAULT 'CNY' COMMENT '币种',
  estimated_cost            DECIMAL(18,8)   NULL COMMENT '估算费用（元）；NULL 表示未定价',
  priced                    TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '是否已定价：1 已计算费用，0 未配置单价',
  event_key                 CHAR(64)        NOT NULL COMMENT '幂等键 SHA-256：source + 会话/任务 + 消息标识 + provider/model',
  occurred_at               DATETIME(3)     NOT NULL COMMENT '用量实际发生时间',
  created_at                DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '入账时间',
  PRIMARY KEY (usage_id),
  UNIQUE KEY uk_token_usage_event (tenant_id, source, event_key),
  KEY idx_token_usage_time (tenant_id, occurred_at),
  KEY idx_token_usage_user (tenant_id, user_id, occurred_at),
  KEY idx_token_usage_org (tenant_id, org_id, occurred_at),
  KEY idx_token_usage_model (tenant_id, provider_id, model_name, occurred_at),
  KEY idx_token_usage_source (tenant_id, source, occurred_at),
  KEY idx_token_usage_task (task_id),
  KEY idx_token_usage_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='模型 token 用量与估算费用明细';
