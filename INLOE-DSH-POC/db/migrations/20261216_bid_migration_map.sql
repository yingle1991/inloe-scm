-- 批次 C：招采存量迁移源 id → 目标 id 映射（一次性迁移的幂等依据）
CREATE TABLE IF NOT EXISTS migration_id_map (
  source_system  VARCHAR(32) NOT NULL COMMENT '来源系统，如 zc-mcp-gateway',
  source_table   VARCHAR(32) NOT NULL COMMENT '来源表，如 project/document/block/clause/finding/artifact',
  source_id      VARCHAR(64) NOT NULL COMMENT '来源主键',
  target_table   VARCHAR(32) NOT NULL COMMENT '目标表，如 bid_project',
  target_id      CHAR(26)    NOT NULL COMMENT '目标主键（前缀 + 22 hex）',
  tenant_id      CHAR(26)    NOT NULL,
  project_id     CHAR(26)    NULL COMMENT '目标项目；项目行与 project_id 相同',
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (source_system, source_table, source_id),
  KEY idx_migration_target (target_table, target_id),
  KEY idx_migration_project (tenant_id, project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='存量迁移 id 映射（勿清理，重跑与回查依赖）';
