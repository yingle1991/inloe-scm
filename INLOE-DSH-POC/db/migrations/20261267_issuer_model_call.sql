-- 看板 #76：B 类模型调用计量逐条落库（主判定/复核、拆批重试尝试、成败、耗时、token）。
-- 只灌 inloe-test；正式库迁移需 Boss 单独批准。代码侧 ensure 建表兜底。
CREATE TABLE IF NOT EXISTS issuer_model_call (
  call_id VARCHAR(64) NOT NULL PRIMARY KEY,
  tenant_id VARCHAR(64) NOT NULL,
  review_id VARCHAR(64) NOT NULL,
  run_id VARCHAR(64) NOT NULL,
  seq INT NOT NULL,
  kind VARCHAR(16) NOT NULL,
  group_label VARCHAR(64) NULL,
  rule_codes VARCHAR(512) NULL,
  attempt INT NOT NULL,
  success TINYINT NOT NULL,
  duration_ms BIGINT NOT NULL,
  prompt_tokens INT NULL,
  completion_tokens INT NULL,
  total_tokens INT NULL,
  error VARCHAR(512) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_model_call_run (tenant_id, run_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
