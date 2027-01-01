-- 本体在线编辑版本表（看板#62）：管理员保存落版本并热生效，历史可回滚
CREATE TABLE IF NOT EXISTS kb_ontology_version (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,
  version_label VARCHAR(64) NOT NULL, config_json MEDIUMTEXT NOT NULL,
  note VARCHAR(500), active TINYINT NOT NULL DEFAULT 0,
  created_by VARCHAR(64), created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_kb_onto_active (tenant_id, active)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
