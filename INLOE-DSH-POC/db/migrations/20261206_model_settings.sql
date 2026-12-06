-- 模型服务商配置（MySQL 8.0，可重复执行）
-- 前端录入的 API Key 只存密文（AES-256-GCM，密钥来自 INLOE_SECRET_KEY 环境变量）。
-- 网关按 tenant 读取本表解析默认模型，并把非官方路由写入 DSH profile patch。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_model_provider (
  tenant_id      VARCHAR(26)  NOT NULL,
  provider_id    VARCHAR(32)  NOT NULL COMMENT '小写标识，作为 DSH provider id',
  display_name   VARCHAR(64)  NOT NULL,
  api_protocol   VARCHAR(32)  NOT NULL DEFAULT 'openai-completions'
                             COMMENT 'openai-completions：自定义兼容端点；deepseek-official：官方直连',
  base_url       VARCHAR(255) NULL COMMENT 'OpenAI 兼容端点，如 https://api.siliconflow.cn/v1',
  api_key_cipher VARCHAR(1024) NULL COMMENT 'v1.<iv>.<cipher>，AES-256-GCM',
  models_json    TEXT         NULL COMMENT '可用模型名 JSON 数组',
  default_model  VARCHAR(64)  NOT NULL,
  is_default     TINYINT(1)   NOT NULL DEFAULT 0,
  enabled        TINYINT(1)   NOT NULL DEFAULT 1,
  created_by     VARCHAR(64)  NOT NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by     VARCHAR(64)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, provider_id),
  KEY idx_model_provider_default (tenant_id, is_default, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='模型服务商配置（Key 加密存储）';

-- gw_task 记录任务级模型覆盖，网关重启/接管后仍按原选择执行
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'model_provider_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN model_provider_id VARCHAR(32) NULL COMMENT ''任务级模型服务商覆盖'' AFTER knowledge_scope',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'model_name'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN model_name VARCHAR(64) NULL COMMENT ''任务级模型名覆盖'' AFTER model_provider_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
