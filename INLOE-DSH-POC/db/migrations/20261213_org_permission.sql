-- 组织权限：用户/组织管理，查询数据权限由“租户 + 项目”改为“所属组织（含下级）”。
-- 适用 MySQL 8.0，可重复执行。
-- 存量数据统一归到各租户的组织树根节点（集团总部），仅根组织用户与管理员可见。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS sys_org (
  org_id     CHAR(26)     NOT NULL COMMENT '组织主键',
  tenant_id  CHAR(26)     NOT NULL COMMENT '企业租户（最外层边界）',
  parent_id  CHAR(26)     NULL COMMENT '上级组织，根节点为空',
  code       VARCHAR(64)  NOT NULL COMMENT '组织编码',
  name       VARCHAR(128) NOT NULL COMMENT '组织名称',
  path       VARCHAR(512) NOT NULL COMMENT '物化路径，形如 /org_x/org_y/，用于子树查询',
  depth      INT          NOT NULL DEFAULT 1 COMMENT '层级，根为 1',
  sort_no    INT          NOT NULL DEFAULT 0,
  status     VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED',
  created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (org_id),
  UNIQUE KEY uk_org_code (tenant_id, code),
  KEY idx_org_parent (tenant_id, parent_id),
  KEY idx_org_path (tenant_id, path(191))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='组织机构（树形，租户内）';

CREATE TABLE IF NOT EXISTS sys_user_org_grant (
  user_id    CHAR(26)    NOT NULL,
  org_id     CHAR(26)    NOT NULL COMMENT '额外可见的组织子树根节点',
  granted_by VARCHAR(64) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id, org_id),
  KEY idx_user_org_grant_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='组织例外授权（树形继承之外的额外可见范围）';

CREATE TABLE IF NOT EXISTS inloe_org_data_credential (
  org_id       VARCHAR(26)  NOT NULL COMMENT '组织主键；问数按用户所属组织选凭证',
  tenant_id    VARCHAR(26)  NOT NULL,
  company_name VARCHAR(128) NOT NULL COMMENT '数仓采购单位全称，须与 company_name 完全一致',
  company_code VARCHAR(64)  NULL,
  token_cipher VARCHAR(1024) NULL COMMENT 'AES-256-GCM 密文',
  base_url     VARCHAR(255) NULL COMMENT '该组织的数仓 MCP 地址，空则用租户/全局地址',
  enabled      TINYINT(1)   NOT NULL DEFAULT 1,
  created_by   VARCHAR(64)  NOT NULL,
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by   VARCHAR(64)  NOT NULL,
  updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (org_id),
  KEY idx_org_cred_tenant (tenant_id, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='组织级数仓数据凭证（令牌加密存储）';

-- ---------- 为业务表补 org_id ----------
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'org_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE sys_user ADD COLUMN org_id CHAR(26) NULL COMMENT ''所属组织 sys_org.org_id'' AFTER project_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'org_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_task ADD COLUMN org_id CHAR(26) NULL COMMENT ''任务归属组织（创建人主组织快照）'' AFTER project_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_project' AND COLUMN_NAME = 'org_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_project ADD COLUMN org_id CHAR(26) NULL COMMENT ''项目归属组织'' AFTER tenant_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'org_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN org_id CHAR(26) NULL COMMENT ''文档归属组织（随项目）'' AFTER project_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ask_conversation' AND COLUMN_NAME = 'org_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE ask_conversation ADD COLUMN org_id CHAR(26) NULL COMMENT ''会话归属组织快照'' AFTER project_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 每个租户建根组织 ----------
INSERT IGNORE INTO sys_org (org_id, tenant_id, parent_id, code, name, path, depth, sort_no, status)
SELECT CONCAT('org_', SUBSTRING(SHA2(t.tenant_id, 256), 1, 22)), t.tenant_id, NULL, 'ROOT', '集团总部',
       CONCAT('/', CONCAT('org_', SUBSTRING(SHA2(t.tenant_id, 256), 1, 22)), '/'), 1, 0, 'ACTIVE'
FROM (
  SELECT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> ''
  UNION SELECT tenant_id FROM bid_task WHERE tenant_id IS NOT NULL AND tenant_id <> ''
  UNION SELECT tenant_id FROM bid_project WHERE tenant_id IS NOT NULL AND tenant_id <> ''
  UNION SELECT tenant_id FROM ask_conversation WHERE tenant_id IS NOT NULL AND tenant_id <> ''
) t;

-- ---------- 存量数据归根组织 ----------
UPDATE sys_user u
JOIN sys_org o ON o.tenant_id = u.tenant_id AND o.parent_id IS NULL
SET u.org_id = o.org_id
WHERE u.org_id IS NULL OR u.org_id = '';

UPDATE bid_task t
JOIN sys_org o ON o.tenant_id = t.tenant_id AND o.parent_id IS NULL
SET t.org_id = o.org_id
WHERE t.org_id IS NULL OR t.org_id = '';

UPDATE bid_project p
JOIN sys_org o ON o.tenant_id = p.tenant_id AND o.parent_id IS NULL
SET p.org_id = o.org_id
WHERE p.org_id IS NULL OR p.org_id = '';

UPDATE bid_document d
JOIN sys_org o ON o.tenant_id = d.tenant_id AND o.parent_id IS NULL
SET d.org_id = o.org_id
WHERE d.org_id IS NULL OR d.org_id = '';

UPDATE ask_conversation c
JOIN sys_org o ON o.tenant_id = c.tenant_id AND o.parent_id IS NULL
SET c.org_id = o.org_id
WHERE c.org_id IS NULL OR c.org_id = '';

-- ---------- 索引 ----------
SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_task' AND INDEX_NAME = 'idx_task_org_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_task ADD KEY idx_task_org_time (tenant_id, org_id, created_at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_project' AND INDEX_NAME = 'idx_project_org'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_project ADD KEY idx_project_org (tenant_id, org_id, stage)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND INDEX_NAME = 'idx_user_org'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE sys_user ADD KEY idx_user_org (tenant_id, org_id)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 网关运行态任务记录所属组织，供内部令牌携带组织身份
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'org_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN org_id VARCHAR(32) NULL AFTER tenant_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
