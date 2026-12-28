CREATE TABLE IF NOT EXISTS inloe_app_project (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(26) NOT NULL,
  owner_user_id VARCHAR(64) NOT NULL,
  slug VARCHAR(64) NOT NULL,
  name VARCHAR(120) NOT NULL,
  description VARCHAR(1000) NOT NULL DEFAULT '',
  status VARCHAR(24) NOT NULL DEFAULT 'DRAFT',
  access_mode VARCHAR(16) NOT NULL DEFAULT 'AUTH',
  access_roles VARCHAR(512) NOT NULL DEFAULT '',
  access_users VARCHAR(2000) NOT NULL DEFAULT '',
  current_version INT NOT NULL DEFAULT 0,
  deployed_version INT NULL,
  deployment_name VARCHAR(128) NULL,
  dsh_agent_profile VARCHAR(64) NOT NULL DEFAULT 'inloe-app-builder',
  dsh_session_id VARCHAR(128) NULL,
  dsh_task_id VARCHAR(64) NULL,
  manifest_json LONGTEXT NULL,
  last_error VARCHAR(1000) NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_inloe_app_slug (slug),
  KEY idx_inloe_app_tenant (tenant_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_app_version (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  app_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  files_json LONGTEXT NOT NULL,
  manifest_json LONGTEXT NOT NULL,
  note VARCHAR(500) NOT NULL DEFAULT '',
  file_count INT NOT NULL DEFAULT 0,
  total_bytes INT NOT NULL DEFAULT 0,
  created_by VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_inloe_app_version (app_id, version_no),
  KEY idx_inloe_app_version_app (app_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_app_binding (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  app_id BIGINT NOT NULL,
  tenant_id VARCHAR(26) NOT NULL,
  agent_profile VARCHAR(64) NOT NULL,
  permissions_json VARCHAR(1000) NOT NULL DEFAULT '[]',
  created_by VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_inloe_app_binding (app_id, agent_profile)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_app_audit (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(26) NOT NULL,
  app_id BIGINT NULL,
  user_id VARCHAR(64) NOT NULL,
  action VARCHAR(64) NOT NULL,
  detail_json TEXT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_inloe_app_audit_app (app_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
