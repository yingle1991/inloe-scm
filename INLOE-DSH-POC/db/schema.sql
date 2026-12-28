-- INLOE DSH POC 数据库初始化（MySQL 8.0）
-- 与《V2.0 技术架构与实施设计》第 7 章对齐：业务数据与运行数据分离，租户字段全表必带。
-- POC 范围：只建支撑端到端链路的最小表集，其余表在正式工程按第 7.2 节补齐。
-- 初始化脚本由 mysql 客户端执行，必须显式声明连接字符集，否则中文种子数据会二次编码。
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS inloe
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE inloe;

-- ---------------------------------------------------------------------------
-- 业务数据组
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS sys_tenant (
  tenant_id    CHAR(26)     NOT NULL COMMENT '租户主键',
  name         VARCHAR(128) NOT NULL COMMENT '企业名称',
  status       VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED',
  quota_daily  INT          NOT NULL DEFAULT 500 COMMENT '日任务配额',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id)
) COMMENT '企业租户';

CREATE TABLE IF NOT EXISTS sys_user (
  user_id         CHAR(26)     NOT NULL COMMENT '用户主键',
  username        VARCHAR(64)  NOT NULL COMMENT '登录名',
  password_hash   VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码摘要',
  display_name    VARCHAR(128) NOT NULL COMMENT '显示名',
  tenant_id       CHAR(26)     NOT NULL COMMENT '所属租户',
  project_id      CHAR(26)     NULL COMMENT '所属项目；管理员可为空',
  supplier_subject VARCHAR(255) NULL COMMENT '供应商账号绑定的投标人主体全称（资料库隔离键）',
  org_id          CHAR(26)     NULL COMMENT '所属组织 sys_org.org_id',
  role            VARCHAR(24)  NOT NULL COMMENT 'SUBMITTER/APPROVER/ADMIN/ANALYST',
  status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED',
  failed_attempts INT          NOT NULL DEFAULT 0 COMMENT '连续登录失败次数',
  locked_until    DATETIME(3)  NULL COMMENT '锁定截止时间',
  last_login_at   DATETIME(3)  NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id),
  UNIQUE KEY uk_user_username (username),
  KEY idx_user_tenant (tenant_id, project_id)
) COMMENT '试点登录账号（集团统一身份接入前使用）';

CREATE TABLE IF NOT EXISTS sys_auth_session (
  session_id  CHAR(26)     NOT NULL COMMENT '会话主键',
  token_hash  CHAR(64)     NOT NULL COMMENT '令牌 SHA-256 摘要（不存明文）',
  user_id     CHAR(26)     NOT NULL COMMENT '所属用户 sys_user.user_id',
  tenant_id   CHAR(26)     NOT NULL COMMENT '所属租户',
  username    VARCHAR(64)  NOT NULL COMMENT '登录名快照',
  role        VARCHAR(24)  NOT NULL COMMENT '角色快照',
  app         VARCHAR(32)  NOT NULL DEFAULT 'inloe' COMMENT '登录应用标识',
  expires_at  DATETIME(3)  NOT NULL COMMENT '令牌过期时间',
  revoked_at  DATETIME(3)  NULL COMMENT '吊销时间；空表示有效',
  created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  last_used_at DATETIME(3) NULL,
  PRIMARY KEY (session_id),
  UNIQUE KEY uk_auth_session_token_hash (token_hash),
  KEY idx_auth_session_user (tenant_id, user_id),
  KEY idx_auth_session_expires (expires_at)
) COMMENT 'API 令牌登录会话（仅存令牌 SHA-256 摘要）';

CREATE TABLE IF NOT EXISTS bid_project (
  project_id   CHAR(26)     NOT NULL COMMENT '项目主键',
  tenant_id    CHAR(26)     NOT NULL COMMENT '所属租户',
  org_id       CHAR(26)     NULL COMMENT '项目归属组织',
  name         VARCHAR(255) NOT NULL COMMENT '项目名称',
  code         VARCHAR(64)  NULL COMMENT '招标编号',
  buyer        VARCHAR(255) NULL COMMENT '招标人/采购单位',
  bidder_role  VARCHAR(16)  NOT NULL DEFAULT 'BIDDER' COMMENT 'BIDDER/TENDERER',
  deadline     DATETIME(3)  NULL COMMENT '投标截止时间',
  stage        VARCHAR(24)  NOT NULL DEFAULT 'tender' COMMENT 'tender 发标/evaluating 评标/awarded 定标/archived 归档',
  note         VARCHAR(1000) NULL COMMENT '备注',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  deleted_at   DATETIME(3)  NULL,
  PRIMARY KEY (project_id),
  KEY idx_project_tenant (tenant_id, stage)
) COMMENT '招投标项目';

CREATE TABLE IF NOT EXISTS bid_document (
  document_id     CHAR(26)     NOT NULL COMMENT '文件主键',
  tenant_id       CHAR(26)     NOT NULL,
  project_id      CHAR(26)     NOT NULL,
  org_id          CHAR(26)     NULL COMMENT '文档归属组织（随项目）',
  filename        VARCHAR(255) NOT NULL,
  kind            VARCHAR(16)  NOT NULL DEFAULT 'tender' COMMENT 'tender/addendum/clarify/bid/boq/other',
  subject         VARCHAR(255) NULL COMMENT '投标人全称（kind=bid/boq）',
  version         VARCHAR(32)  NOT NULL DEFAULT 'V1.0',
  page_count      INT          NOT NULL DEFAULT 0,
  content_hash    CHAR(64)     NOT NULL COMMENT '内容指纹，用于证据校验',
  status          VARCHAR(24)  NOT NULL DEFAULT 'PARSING' COMMENT 'PARSING/READY/FAILED',
  parse_status    VARCHAR(16)  NULL COMMENT 'STORED/PARSING/PARSED/FAILED',
  storage_key     VARCHAR(512) NOT NULL COMMENT '对象存储键',
  created_by      CHAR(26)     NULL COMMENT '上传人 sys_user.user_id',
  size_bytes      BIGINT UNSIGNED NULL COMMENT '对象字节数（HEAD 校验）',
  content_type    VARCHAR(128) NULL COMMENT '上传声明的 MIME',
  etag            VARCHAR(64)  NULL COMMENT '对象 ETag（去引号）',
  uploaded_at     DATETIME(3)  NULL COMMENT '校验通过时间',
  task_id         CHAR(26)     NULL COMMENT '首次引用该文件的任务',
  runtime_file_id VARCHAR(64)  NULL COMMENT '网关内文件标识',
  failure_reason  VARCHAR(255) NULL COMMENT '校验失败原因码/说明',
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (document_id),
  KEY idx_document_project (tenant_id, project_id, version),
  KEY idx_document_kind (tenant_id, project_id, kind),
  KEY idx_document_task (task_id),
  KEY idx_document_status (tenant_id, status, created_at)
) COMMENT '项目文件';

-- 兼容已存在的库：补对象直传归集字段（与 db/migrations/20261205_object_storage.sql 一致）
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'created_by'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN created_by CHAR(26) NULL COMMENT ''上传人 sys_user.user_id'' AFTER storage_key',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'size_bytes'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN size_bytes BIGINT UNSIGNED NULL COMMENT ''对象字节数（HEAD 校验）'' AFTER created_by',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'content_type'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN content_type VARCHAR(128) NULL COMMENT ''上传声明的 MIME'' AFTER size_bytes',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'etag'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN etag VARCHAR(64) NULL COMMENT ''对象 ETag（去引号）'' AFTER content_type',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'uploaded_at'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN uploaded_at DATETIME(3) NULL COMMENT ''校验通过时间'' AFTER etag',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'task_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN task_id CHAR(26) NULL COMMENT ''首次引用该文件的任务'' AFTER uploaded_at',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'runtime_file_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN runtime_file_id VARCHAR(64) NULL COMMENT ''网关内文件标识'' AFTER task_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'failure_reason'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN failure_reason VARCHAR(255) NULL COMMENT ''校验失败原因码/说明'' AFTER runtime_file_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND INDEX_NAME = 'idx_document_task'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_document ADD KEY idx_document_task (task_id)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND INDEX_NAME = 'idx_document_status'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_document ADD KEY idx_document_status (tenant_id, status, created_at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 兼容已存在的库：补招投标业务域字段（与 db/migrations/20261211_bid_domain.sql 一致）
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'kind'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT ''tender'' COMMENT ''tender/addendum/clarify/bid/boq/other'' AFTER filename',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'subject'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN subject VARCHAR(255) NULL COMMENT ''投标人全称（kind=bid/boq）'' AFTER kind',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'parse_status'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN parse_status VARCHAR(16) NULL COMMENT ''STORED/PARSING/PARSED/FAILED'' AFTER status',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_document' AND INDEX_NAME = 'idx_document_kind'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_document ADD KEY idx_document_kind (tenant_id, project_id, kind)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 招投标业务域：文本块 / 条款 / 结论 / 产物（与 db/migrations/20261211_bid_domain.sql 一致）
CREATE TABLE IF NOT EXISTS bid_block (
  block_id     CHAR(26)     NOT NULL COMMENT '文本块主键',
  tenant_id    CHAR(26)     NOT NULL,
  project_id   CHAR(26)     NOT NULL,
  document_id  CHAR(26)     NOT NULL,
  seq          INT          NOT NULL COMMENT '文档流序号，从 0 开始',
  kind         VARCHAR(16)  NOT NULL COMMENT 'para/heading/table_row',
  style        VARCHAR(64)  NULL COMMENT '原始样式名',
  level        TINYINT      NULL COMMENT '标题层级',
  chapter      VARCHAR(255) NULL COMMENT '章节标题',
  section      VARCHAR(255) NULL COMMENT '节标题',
  page         INT          NULL COMMENT '页码；docx 无真实分页时取自目录条目',
  table_index  INT          NULL COMMENT '表序号（kind=table_row）',
  row_index    INT          NULL COMMENT '行序号（kind=table_row）',
  `text`       MEDIUMTEXT   NOT NULL COMMENT '块正文（原文，不加工）',
  char_count   INT          NOT NULL DEFAULT 0,
  cells        JSON         NULL COMMENT '表格行单元格',
  locator      VARCHAR(512) NULL COMMENT '可读定位：文件 § 章 / 节 · 表T行 · 块#序号',
  source_hash  CHAR(64)     NOT NULL COMMENT '文本指纹（抹空白后 sha256），用于补遗比对与跨文件查重',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (block_id),
  UNIQUE KEY uk_block_doc_seq (document_id, seq),
  KEY idx_block_project (tenant_id, project_id, chapter),
  KEY idx_block_hash (source_hash)
) COMMENT '文档文本块（原文定位最小单元）';

CREATE TABLE IF NOT EXISTS bid_clause (
  clause_id    CHAR(26)     NOT NULL,
  tenant_id    CHAR(26)     NOT NULL,
  project_id   CHAR(26)     NOT NULL,
  document_id  CHAR(26)     NOT NULL,
  category     VARCHAR(24)  NOT NULL COMMENT 'qualification/disqualify/mandatory/format/scoring/drafting/technical/other/manual_review/excluded',
  theme        VARCHAR(24)  NULL COMMENT '内容主题：bond/personnel/performance/license/finance/credit/price/delivery/format_sign/evaluation/tech_param/tech_solution/ip_other/unclassified',
  code         VARCHAR(64)  NULL COMMENT '条款编号',
  title        VARCHAR(255) NULL,
  body         MEDIUMTEXT   NULL COMMENT '条款正文（可能被截断，按 clause_id + source_hash 回查原文）',
  chapter      VARCHAR(255) NULL,
  section      VARCHAR(255) NULL,
  page         INT          NULL,
  locator      VARCHAR(512) NULL,
  source_hash  CHAR(64)     NULL,
  keywords     VARCHAR(512) NULL COMMENT '规则命中的锚点词，逗号分隔',
  theme_rule   VARCHAR(512) NULL COMMENT '主题命中锚点与交叉线索',
  enabled      TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否纳入审查与导出（项目级启停）',
  seq          INT          NULL COMMENT '条款在文档内的顺序',
  method       VARCHAR(16)  NOT NULL DEFAULT 'rule' COMMENT 'rule/llm_assist/manual',
  rule_ref     VARCHAR(512) NULL COMMENT '命中的规则与锚点说明',
  indexed_at   DATETIME(3)  NULL COMMENT '主题索引回写时间',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (clause_id),
  KEY idx_clause_project (tenant_id, project_id, category, enabled),
  KEY idx_clause_theme (tenant_id, project_id, theme),
  KEY idx_clause_doc (document_id, category)
) COMMENT '招标要求条款（十类归口）';

-- 兼容已存在的库：补主题索引字段（与 db/migrations/20261212_bid_clause_index.sql 一致）
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_clause' AND COLUMN_NAME = 'theme_rule'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_clause ADD COLUMN theme_rule VARCHAR(512) NULL COMMENT ''主题命中锚点与交叉线索'' AFTER keywords',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_clause' AND COLUMN_NAME = 'indexed_at'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_clause ADD COLUMN indexed_at DATETIME(3) NULL COMMENT ''主题索引回写时间'' AFTER rule_ref',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS bid_finding (
  finding_id   CHAR(26)      NOT NULL,
  tenant_id    CHAR(26)      NOT NULL,
  project_id   CHAR(26)      NOT NULL,
  document_id  CHAR(26)      NULL,
  clause_id    CHAR(26)      NULL,
  check_code   VARCHAR(32)   NOT NULL COMMENT '检查项编号，如 A05/B01/C05 或围串标 D01..D08',
  subject      VARCHAR(255)  NULL COMMENT '涉及主体（评标侧填投标人全称）',
  verdict      VARCHAR(24)   NOT NULL COMMENT 'supported/violated/suspect/insufficient/not_applicable',
  severity     VARCHAR(16)   NOT NULL DEFAULT 'MEDIUM' COMMENT 'BLOCKER/HIGH/MEDIUM/LOW',
  suggestion   VARCHAR(1024) NULL COMMENT '修改建议',
  level        VARCHAR(8)    NULL COMMENT '证据等级 Level-1..Level-4',
  confidence   DECIMAL(4,3)  NULL COMMENT '置信度 0..1',
  evidence     MEDIUMTEXT    NULL COMMENT '异常事实与原始出处（不进审计明文）',
  method       VARCHAR(512)  NULL COMMENT '检测方法',
  rule_ref     VARCHAR(512)  NULL COMMENT '对应条款/规则依据',
  limitation   VARCHAR(1024) NULL COMMENT '证据局限（缺日志、扫描件无法验章等）',
  source_hash  CHAR(64)      NULL,
  chain_id     VARCHAR(64)   NULL COMMENT '组合证据链 id',
  reviewer     VARCHAR(100)  NULL,
  review_note  VARCHAR(2000) NULL,
  reviewed_at  DATETIME(3)   NULL,
  status       VARCHAR(16)   NOT NULL DEFAULT 'open' COMMENT 'open/confirmed/rejected/clarified',
  created_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (finding_id),
  KEY idx_finding_project (tenant_id, project_id, check_code, status),
  KEY idx_finding_clause (clause_id),
  KEY idx_finding_subject (tenant_id, project_id, subject),
  KEY idx_finding_severity (tenant_id, project_id, severity)
) COMMENT '审查/核查结论（五档 + 证据四要素 + 严重度/修改建议）';

-- 兼容已存在的库：补事前审核严重度与修改建议（与 db/migrations/20261221_bid_finding_precheck.sql 一致）
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'severity'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_finding ADD COLUMN severity VARCHAR(16) NOT NULL DEFAULT ''MEDIUM'' COMMENT ''BLOCKER/HIGH/MEDIUM/LOW'' AFTER verdict',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'suggestion'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_finding ADD COLUMN suggestion VARCHAR(1024) NULL COMMENT ''修改建议'' AFTER severity',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_finding' AND INDEX_NAME = 'idx_finding_severity'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_finding ADD KEY idx_finding_severity (tenant_id, project_id, severity)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS bid_artifact (
  artifact_id  CHAR(26)      NOT NULL,
  tenant_id    CHAR(26)      NOT NULL,
  project_id   CHAR(26)      NOT NULL,
  kind         VARCHAR(16)   NOT NULL COMMENT 'plan/report/other',
  name         VARCHAR(255)  NOT NULL,
  storage_key  VARCHAR(512)  NOT NULL COMMENT '对象存储键',
  sha256       CHAR(64)      NULL,
  size_bytes   BIGINT UNSIGNED NULL,
  summary      VARCHAR(512)  NULL,
  created_by   VARCHAR(64)   NULL,
  created_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (artifact_id),
  KEY idx_artifact_project (tenant_id, project_id, kind)
) COMMENT '导出产物（分派清单/解读报告）';

-- ---------------------------------------------------------------------------
-- 存量迁移 id 映射（批次 C；与 db/migrations/20261216_bid_migration_map.sql 保持一致）
-- ---------------------------------------------------------------------------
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

CREATE TABLE IF NOT EXISTS bid_task (
  task_id           CHAR(26)    NOT NULL COMMENT '任务主键',
  tenant_id         CHAR(26)    NOT NULL,
  project_id        CHAR(26)    NOT NULL,
  org_id            CHAR(26)    NULL COMMENT '任务归属组织（创建人主组织快照）',
  agent_id          VARCHAR(64) NOT NULL COMMENT '数字员工标识，如 bid-analysis',
  task_type         VARCHAR(48) NOT NULL,
  client_request_id VARCHAR(64) NULL COMMENT '幂等键',
  created_by        VARCHAR(26) NULL COMMENT '创建人 sys_user.user_id',
  state             VARCHAR(24) NOT NULL COMMENT '九态：CREATED/AUTHORIZED/QUEUED/RUNNING/WAITING_APPROVAL/COMPLETED/FAILED/CANCELLED/TIMEOUT',
  state_changed_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  session_ref       VARCHAR(64) NULL COMMENT 'DSH 会话引用，不存会话内容',
  input_digest      CHAR(64)    NULL COMMENT '输入参数摘要，用于复现',
  approval_required TINYINT(1)  NOT NULL DEFAULT 0,
  checklist_profile_id CHAR(26) NULL COMMENT '任务使用的标注清单快照',
  checklist_version INT         NULL COMMENT '标注清单版本号',
  deadline_at       DATETIME(3) NULL COMMENT '任务级超时基准',
  error_code        VARCHAR(48) NULL,
  result_ref        VARCHAR(128) NULL COMMENT '结果对象存储键',
  result_json       JSON        NULL COMMENT 'POC 直存结果原文；生产应由 result_ref 指向对象存储',
  result_schema_version INT    NOT NULL DEFAULT 1 COMMENT '结果 schema 主版本（tender-analysis/v1 → 1）',
  created_at        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (task_id),
  UNIQUE KEY uk_task_request (client_request_id),
  KEY idx_task_board (tenant_id, project_id, state, state_changed_at),
  KEY idx_task_creator_time (tenant_id, created_by, created_at),
  KEY idx_task_project_time (tenant_id, project_id, created_at)
) COMMENT '数字员工任务（业务状态由 INLOE 管理）';

-- 兼容已存在的库：早期版本没有 result_json，初始化脚本需要可重复执行
SET @has_result_json := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'result_json'
);
SET @ddl := IF(@has_result_json = 0,
  'ALTER TABLE bid_task ADD COLUMN result_json JSON NULL COMMENT ''POC 直存结果原文'' AFTER result_ref',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 兼容已存在的库：W3-F3 结果 schema 版本列（导出响应头 X-Result-Schema-Version）
SET @has_result_schema_version := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'result_schema_version'
);
SET @ddl := IF(@has_result_schema_version = 0,
  'ALTER TABLE bid_task ADD COLUMN result_schema_version INT NOT NULL DEFAULT 1 COMMENT ''结果 schema 主版本'' AFTER result_json',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 兼容已存在的库：重试失败任务需要原始创建请求快照
SET @has_request_json := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'request_json'
);
SET @ddl := IF(@has_request_json = 0,
  'ALTER TABLE bid_task ADD COLUMN request_json JSON NULL COMMENT ''创建请求快照，供失败重试克隆'' AFTER input_digest',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 兼容已存在的库：补创建人字段，用于审批职责分离（提交人 ≠ 审批人）
SET @has_created_by := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND COLUMN_NAME = 'created_by'
);
SET @ddl := IF(@has_created_by = 0,
  'ALTER TABLE bid_task ADD COLUMN created_by VARCHAR(26) NULL COMMENT ''创建人 sys_user.user_id'' AFTER client_request_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 兼容已存在的库：W3-F1 任务列表查询索引（新建表已内联，旧表在此补齐）
SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND INDEX_NAME = 'idx_task_creator_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_task ADD KEY idx_task_creator_time (tenant_id, created_by, created_at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'bid_task' AND INDEX_NAME = 'idx_task_project_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_task ADD KEY idx_task_project_time (tenant_id, project_id, created_at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS bid_task_event (
  event_id   CHAR(40)    NOT NULL COMMENT '事件主键，形如 evt_<task>_<seq>',
  task_id    CHAR(26)    NOT NULL,
  seq        INT         NOT NULL COMMENT '同一任务内单调递增且连续',
  type       VARCHAR(40) NOT NULL COMMENT '九种事件类型',
  payload    JSON        NULL COMMENT '不含模型思维链，仅结构化步骤与工具调用',
  at         DATETIME(3) NOT NULL,
  PRIMARY KEY (event_id),
  UNIQUE KEY uk_event_seq (task_id, seq)
) COMMENT '任务事件投影';

CREATE TABLE IF NOT EXISTS bid_evidence (
  evidence_id  CHAR(26)    NOT NULL,
  tenant_id    CHAR(26)    NOT NULL,
  task_id      CHAR(26)    NOT NULL,
  level        CHAR(1)     NOT NULL COMMENT 'A 算法可复现 / B 元数据比对 / C 模型解释',
  source_type  VARCHAR(24) NOT NULL COMMENT 'ORIGINAL/METADATA/COMPUTED',
  document_id  CHAR(26)    NULL,
  page         INT         NULL,
  clause_no    VARCHAR(64) NULL,
  content_hash CHAR(64)    NULL,
  excerpt      TEXT        NULL,
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (evidence_id),
  KEY idx_evidence_task (task_id, level)
) COMMENT '证据及来源（四字段不为空：level/source_type/document_id/page）';

CREATE TABLE IF NOT EXISTS bid_review (
  review_id   CHAR(26)    NOT NULL,
  tenant_id   CHAR(26)    NOT NULL,
  task_id     CHAR(26)    NOT NULL,
  reviewer_id VARCHAR(64) NOT NULL,
  decision    VARCHAR(16) NOT NULL COMMENT 'APPROVE/REJECT/REVISE',
  reason_code VARCHAR(40) NULL COMMENT '结构化原因码，禁止只存“同意”',
  reason      VARCHAR(512) NULL,
  at          DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (review_id),
  KEY idx_review_task (task_id)
) COMMENT '人工审核（与 AI 结论物理分离）';

-- ---------------------------------------------------------------------------
-- 企业标注组（W4-A1；与 db/migrations/20261210_w4_annotation.sql 保持一致）
-- 清单为配置数据：草稿可编辑，发布生成不可变版本；任务绑定 profile+version。
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS bid_annotation_profile (
  profile_id         CHAR(26)     NOT NULL,
  tenant_id          CHAR(26)     NOT NULL COMMENT 'GROUP 级固定为集团租户',
  name               VARCHAR(128) NOT NULL,
  scope_level        VARCHAR(16)  NOT NULL COMMENT 'GROUP/ENTERPRISE',
  description        VARCHAR(512) NULL,
  status             VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/INACTIVE',
  is_default         TINYINT(1)   NOT NULL DEFAULT 0,
  min_amount         DECIMAL(18,2) NULL COMMENT '适用金额下限（元，不含税，含）',
  max_amount         DECIMAL(18,2) NULL COMMENT '适用金额上限（元，不含税，不含）',
  current_version_id CHAR(26)     NULL,
  created_by         VARCHAR(64)  NOT NULL,
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (profile_id),
  UNIQUE KEY uk_annotation_profile_name (tenant_id, name),
  KEY idx_annotation_profile_scope (tenant_id, scope_level, status)
) COMMENT '企业标注清单';

CREATE TABLE IF NOT EXISTS bid_annotation_version (
  version_id     CHAR(26)     NOT NULL,
  profile_id     CHAR(26)     NOT NULL,
  version_no     INT          NOT NULL,
  status         VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/REVIEWING/PUBLISHED/RETIRED',
  snapshot_json  LONGTEXT     NULL COMMENT '发布时冻结的条目快照',
  item_count     INT          NOT NULL DEFAULT 0,
  change_note    VARCHAR(512) NULL,
  submitted_by   VARCHAR(64)  NULL,
  submitted_at   DATETIME(3)  NULL,
  reviewed_by    VARCHAR(64)  NULL,
  reviewed_at    DATETIME(3)  NULL,
  review_comment VARCHAR(512) NULL,
  published_by   VARCHAR(64)  NULL,
  published_at   DATETIME(3)  NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (version_id),
  UNIQUE KEY uk_annotation_version_no (profile_id, version_no),
  KEY idx_annotation_version_status (profile_id, status)
) COMMENT '企业标注清单版本';

CREATE TABLE IF NOT EXISTS bid_annotation_item (
  item_id     CHAR(26)     NOT NULL,
  profile_id  CHAR(26)     NOT NULL,
  group_name  VARCHAR(64)  NOT NULL,
  clause_ref  VARCHAR(64)  NULL,
  content     VARCHAR(2000) NOT NULL,
  consequence VARCHAR(128) NULL,
  keywords    VARCHAR(512) NULL COMMENT '逗号分隔的辅助匹配词',
  enabled     TINYINT(1)   NOT NULL DEFAULT 1,
  sort_order  INT          NOT NULL DEFAULT 0,
  updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (item_id),
  KEY idx_annotation_item_profile (profile_id, group_name, sort_order)
) COMMENT '企业标注条目（草稿）';

CREATE TABLE IF NOT EXISTS bid_annotation_project_binding (
  tenant_id  CHAR(26)    NOT NULL,
  project_id CHAR(26)    NOT NULL,
  profile_id CHAR(26)    NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, project_id),
  KEY idx_annotation_project_binding_profile (profile_id)
) COMMENT '项目指定标注清单（项目指定 > 企业区间清单 > 默认清单）';

-- ---------------------------------------------------------------------------
-- 运行数据组（DSH 执行侧，只存引用与投影）
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS bid_agent_execution (
  execution_id CHAR(26)    NOT NULL,
  tenant_id    CHAR(26)    NOT NULL,
  task_id      CHAR(26)    NOT NULL,
  session_ref  VARCHAR(64) NOT NULL COMMENT 'DSH Session 引用',
  agent_id     VARCHAR(64) NOT NULL,
  model_ref    VARCHAR(64) NULL COMMENT '模型与提示模板版本',
  step_count   INT         NOT NULL DEFAULT 0,
  duration_ms  INT         NULL,
  token_usage  INT         NULL,
  started_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  ended_at     DATETIME(3) NULL,
  PRIMARY KEY (execution_id),
  KEY idx_execution_task (task_id),
  KEY idx_execution_session (session_ref)
) COMMENT 'Agent 执行记录';

CREATE TABLE IF NOT EXISTS bid_tool_call (
  call_id      CHAR(26)    NOT NULL,
  tenant_id    CHAR(26)    NOT NULL,
  execution_id CHAR(26)    NOT NULL,
  tool_name    VARCHAR(64) NOT NULL,
  tool_level   VARCHAR(4)  NOT NULL COMMENT 'T1/T2/T3/T4',
  args_digest  CHAR(64)    NULL COMMENT '入参摘要，不存明文敏感参数',
  result_ok    TINYINT(1)  NOT NULL DEFAULT 1,
  error_code   VARCHAR(48) NULL,
  duration_ms  INT         NULL,
  at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (call_id),
  KEY idx_tool_call_execution (execution_id, tool_name)
) COMMENT '工具调用记录（审计基线）';

CREATE TABLE IF NOT EXISTS sys_audit_log (
  audit_id  CHAR(26)    NOT NULL,
  tenant_id CHAR(26)    NOT NULL,
  actor     VARCHAR(64) NOT NULL COMMENT '用户标识或数字员工标识',
  actor_type VARCHAR(16) NOT NULL COMMENT 'HUMAN/AGENT/SYSTEM',
  action    VARCHAR(48) NOT NULL,
  object    VARCHAR(128) NOT NULL,
  detail    JSON        NULL,
  at        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (audit_id),
  KEY idx_audit_tenant_time (tenant_id, at),
  KEY idx_audit_action_time (tenant_id, action, at),
  KEY idx_audit_object_time (tenant_id, object, at)
) COMMENT '审计日志（七项基线：谁/何时/对什么/做什么/依据/结果/为什么）';

-- 兼容已存在的库：W3-F1 审计查询索引（新建表已内联，旧表在此补齐）
SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'sys_audit_log' AND INDEX_NAME = 'idx_audit_action_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE sys_audit_log ADD KEY idx_audit_action_time (tenant_id, action, at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'sys_audit_log' AND INDEX_NAME = 'idx_audit_object_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE sys_audit_log ADD KEY idx_audit_object_time (tenant_id, object, at)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 网关运行态组（W2-A1；与 db/migrations/20261205_runtime_state.sql 保持一致）
-- 网关写 gw_*，Java 继续写 bid_* 业务投影，两者以 task_id 关联。
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gw_task (
  task_id           VARCHAR(32)  NOT NULL COMMENT '任务主键',
  tenant_id         VARCHAR(32)  NOT NULL COMMENT '租户',
  org_id            VARCHAR(32)  NULL COMMENT '任务所属组织（数据可见性与数仓凭证按组织解析）',
  project_id        VARCHAR(32)  NOT NULL COMMENT '项目',
  task_type         VARCHAR(48)  NOT NULL COMMENT '任务类型',
  agent_profile     VARCHAR(64)  NOT NULL COMMENT '数字员工标识',
  client_request_id VARCHAR(64)  NULL COMMENT '幂等键；同一租户内唯一',
  created_by        VARCHAR(64)  NULL COMMENT '创建人（业务侧用户标识，用于审批自审排除）',
  state             VARCHAR(24)  NOT NULL COMMENT '九态',
  state_changed_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  approval_required TINYINT(1)   NOT NULL DEFAULT 0,
  tool_allowlist    JSON         NULL COMMENT '工具白名单',
  knowledge_scope   VARCHAR(32)  NOT NULL DEFAULT 'project',
  model_provider_id VARCHAR(32)  NULL COMMENT '任务级模型服务商覆盖',
  model_name        VARCHAR(64)  NULL COMMENT '任务级模型名覆盖',
  deadline_at       DATETIME(3)  NULL COMMENT '任务级截止时间',
  timeout_at        DATETIME(3)  NULL COMMENT '实际超时时间',
  approval_timeout_at DATETIME(3) NULL COMMENT '审批超时时间；min(timeout_at, requested_at+N)',
  tool_call_count   INT          NOT NULL DEFAULT 0,
  input             JSON         NOT NULL COMMENT '任务输入',
  result            JSON         NULL COMMENT '结构化结果',
  error_code        VARCHAR(48)  NULL,
  session_ref       VARCHAR(64)  NULL COMMENT 'DSH 会话引用',
  owner_instance_id VARCHAR(64)  NULL COMMENT '当前持有副本；多副本恢复按租约判断',
  owner_heartbeat_at DATETIME(3) NULL COMMENT '持有副本最近心跳；过期视为孤儿',
  version           BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (task_id),
  UNIQUE KEY uk_gw_task_request (tenant_id, client_request_id),
  KEY idx_gw_task_state (state, updated_at),
  KEY idx_gw_task_owner (owner_instance_id, owner_heartbeat_at),
  KEY idx_gw_task_board (tenant_id, project_id, state, state_changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='网关运行态任务';

CREATE TABLE IF NOT EXISTS gw_task_approval (
  approval_id     VARCHAR(32)  NOT NULL,
  task_id         VARCHAR(32)  NOT NULL,
  tool_name       VARCHAR(64)  NOT NULL,
  approval_level  VARCHAR(4)   NOT NULL COMMENT 'T1/T2/T3/T4',
  reason          VARCHAR(512) NULL COMMENT '审批请求原因',
  status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED/CANCELLED',
  decision        VARCHAR(16)  NULL COMMENT 'approve/reject',
  reviewer_id     VARCHAR(64)  NULL,
  reason_text     VARCHAR(512) NULL COMMENT '审批处理原因',
  requested_at    DATETIME(3)  NOT NULL,
  resolved_at     DATETIME(3)  NULL,
  version         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (approval_id),
  KEY idx_gw_approval_task (task_id, status, requested_at),
  KEY idx_gw_approval_pending_time (status, requested_at, approval_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='网关运行态审批';

-- 兼容已存在的库：任务所属组织（网关运行态）
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'org_id'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN org_id VARCHAR(32) NULL AFTER tenant_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 兼容已存在的库：W3-G1 审批待办查询所需列与索引
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'created_by'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN created_by VARCHAR(64) NULL AFTER client_request_id',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task_approval' AND INDEX_NAME = 'idx_gw_approval_pending_time'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE gw_task_approval ADD KEY idx_gw_approval_pending_time (status, requested_at, approval_id)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 兼容已存在的库：W3-G2 审批超时时间
SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'gw_task' AND COLUMN_NAME = 'approval_timeout_at'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE gw_task ADD COLUMN approval_timeout_at DATETIME(3) NULL AFTER timeout_at',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS gw_task_event (
  event_id   VARCHAR(48) NOT NULL COMMENT '形如 evt_<task>_<seq>',
  task_id    VARCHAR(32) NOT NULL,
  seq        INT UNSIGNED NOT NULL COMMENT '同一任务内单调递增且连续',
  type       VARCHAR(40) NOT NULL COMMENT '九种事件类型',
  payload    JSON        NULL COMMENT '不含模型思维链',
  at         DATETIME(3) NOT NULL,
  PRIMARY KEY (event_id),
  UNIQUE KEY uk_gw_event_seq (task_id, seq),
  KEY idx_gw_event_task_at (task_id, at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='网关运行态事件（SSE 回放事实源）';

CREATE TABLE IF NOT EXISTS gw_task_execution (
  execution_id        VARCHAR(32) NOT NULL,
  task_id             VARCHAR(32) NOT NULL,
  session_ref         VARCHAR(64) NULL,
  runtime             VARCHAR(16) NOT NULL COMMENT 'mock/dsh',
  pid                 INT         NULL,
  started_at          DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  ended_at            DATETIME(3) NULL,
  exit_code           INT         NULL,
  cancel_requested_at DATETIME(3) NULL,
  process_exited_at   DATETIME(3) NULL,
  PRIMARY KEY (execution_id),
  KEY idx_gw_exec_task (task_id, started_at),
  KEY idx_gw_exec_session (session_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='网关运行态执行记录（含取消时延）';

-- ---------------------------------------------------------------------------
-- 示例数据（POC 演示用，正式环境禁止写入）
-- ---------------------------------------------------------------------------
INSERT IGNORE INTO sys_tenant (tenant_id, name) VALUES ('tenant_001', '演示企业（POC）');
INSERT IGNORE INTO bid_project (project_id, tenant_id, name, deadline, stage)
VALUES ('project_001', 'tenant_001', '滨江新区污水处理厂提标改造工程施工总承包', '2026-12-11 09:30:00.000', 'tender');
-- ---------------------------------------------------------------------------
-- 模型服务商配置（前端录入，Key 仅存密文；见 db/migrations/20261206_model_settings.sql）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS inloe_model_provider (
  tenant_id      VARCHAR(26)  NOT NULL,
  provider_id    VARCHAR(32)  NOT NULL,
  display_name   VARCHAR(64)  NOT NULL,
  api_protocol   VARCHAR(32)  NOT NULL DEFAULT 'openai-completions',
  base_url       VARCHAR(255) NULL,
  api_key_cipher VARCHAR(1024) NULL,
  models_json    TEXT         NULL,
  default_model  VARCHAR(64)  NOT NULL,
  is_default     TINYINT(1)   NOT NULL DEFAULT 0,
  is_fallback    TINYINT(1)   NOT NULL DEFAULT 0,
  enabled        TINYINT(1)   NOT NULL DEFAULT 1,
  created_by     VARCHAR(64)  NOT NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by     VARCHAR(64)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, provider_id),
  KEY idx_model_provider_default (tenant_id, is_default, enabled),
  KEY idx_model_provider_fallback (tenant_id, is_fallback, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='模型服务商配置（Key 加密存储）';

-- ---------------------------------------------------------------------------
-- 问数会话（M3；与 db/migrations/20261213_ask_conversation.sql 保持一致）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS ask_conversation (
  conversation_id VARCHAR(26)  NOT NULL,
  tenant_id       CHAR(26)     NOT NULL,
  project_id      CHAR(26)     NOT NULL,
  org_id          CHAR(26)     NULL COMMENT '会话归属组织快照',
  user_id         CHAR(26)     NOT NULL,
  title           VARCHAR(120) NOT NULL DEFAULT '新对话',
  status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DELETED',
  last_message_at DATETIME(3)  NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (conversation_id),
  KEY idx_ask_conv_user (tenant_id, user_id, status, last_message_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='问数会话';

CREATE TABLE IF NOT EXISTS ask_message (
  message_id        VARCHAR(26) NOT NULL,
  conversation_id   VARCHAR(26) NOT NULL,
  tenant_id         CHAR(26)    NOT NULL,
  user_id           CHAR(26)    NOT NULL,
  role              VARCHAR(12) NOT NULL COMMENT 'user/assistant',
  content           MEDIUMTEXT  NULL,
  status            VARCHAR(16) NOT NULL DEFAULT 'DONE' COMMENT 'RUNNING/DONE/FAILED',
  task_id           VARCHAR(32) NULL COMMENT '网关 bid-ask 任务',
  client_request_id VARCHAR(64) NULL COMMENT '客户端幂等键（仅用户消息）',
  citations         JSON        NULL,
  data_meta         JSON        NULL,
  used_tools        JSON        NULL,
  limits_json       JSON        NULL,
  error_code        VARCHAR(48) NULL,
  created_at        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (message_id),
  UNIQUE KEY uk_ask_msg_request (conversation_id, client_request_id),
  KEY idx_ask_msg_conv (conversation_id, created_at),
  KEY idx_ask_msg_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='问数消息（用户问题与助手答复）';

-- ---------------------------------------------------------------------------
-- 租户企业数据凭证（方案二；与 db/migrations/20261214_data_credential.sql 保持一致）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS inloe_data_credential (
  tenant_id      VARCHAR(26)  NOT NULL,
  company_name   VARCHAR(128) NOT NULL COMMENT '数仓采购单位全称，须与 company_name 完全一致',
  company_code   VARCHAR(64)  NULL COMMENT '企业编码，仅用于展示与核对',
  token_cipher   VARCHAR(1024) NULL COMMENT 'v1.<iv>.<cipher>，AES-256-GCM',
  base_url       VARCHAR(255) NULL COMMENT '该租户的数仓 MCP 地址，空则用全局 INLOE_DATA_MCP_URL',
  enabled        TINYINT(1)   NOT NULL DEFAULT 1,
  created_by     VARCHAR(64)  NOT NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by     VARCHAR(64)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='租户企业数据凭证（令牌加密存储）';

-- ---------------------------------------------------------------------------
-- 组织机构与例外授权（权限按所属组织判定；租户仅作为企业边界）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_org (
  org_id     CHAR(26)     NOT NULL COMMENT '组织主键',
  tenant_id  CHAR(26)     NOT NULL COMMENT '企业租户',
  parent_id  CHAR(26)     NULL COMMENT '上级组织，根节点为空',
  code       VARCHAR(64)  NOT NULL COMMENT '组织编码',
  name       VARCHAR(128) NOT NULL COMMENT '组织名称',
  path       VARCHAR(512) NOT NULL COMMENT '物化路径 /org_x/org_y/',
  depth      INT          NOT NULL DEFAULT 1,
  sort_no    INT          NOT NULL DEFAULT 0,
  status     VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (org_id),
  UNIQUE KEY uk_org_code (tenant_id, code),
  KEY idx_org_parent (tenant_id, parent_id),
  KEY idx_org_path (tenant_id, path(191))
) COMMENT '组织机构（树形）';

CREATE TABLE IF NOT EXISTS sys_user_org_grant (
  user_id    CHAR(26)    NOT NULL,
  org_id     CHAR(26)    NOT NULL COMMENT '额外可见的组织子树根节点',
  granted_by VARCHAR(64) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id, org_id),
  KEY idx_user_org_grant_org (org_id)
) COMMENT '组织例外授权';

CREATE TABLE IF NOT EXISTS inloe_org_data_credential (
  org_id       VARCHAR(26)  NOT NULL,
  tenant_id    VARCHAR(26)  NOT NULL,
  company_name VARCHAR(128) NOT NULL,
  company_code VARCHAR(64)  NULL,
  token_cipher VARCHAR(1024) NULL,
  base_url     VARCHAR(255) NULL,
  enabled      TINYINT(1)   NOT NULL DEFAULT 1,
  created_by   VARCHAR(64)  NOT NULL,
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by   VARCHAR(64)  NOT NULL,
  updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (org_id),
  KEY idx_org_cred_tenant (tenant_id, enabled)
) COMMENT '组织级数仓数据凭证';

-- ---------------------------------------------------------------------------
-- 标书评标流程编排（与 db/migrations/20261219_bid_eval_flow.sql 保持一致）
-- 五阶段 extract → tender → bid_parse → scoring → report，串联九个 BBMG 数字员工。
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS bid_eval_flow (
  flow_id         CHAR(26)     NOT NULL COMMENT '评标流程主键',
  tenant_id       VARCHAR(26)  NOT NULL,
  project_id      CHAR(26)     NOT NULL,
  org_id          VARCHAR(32)  NULL COMMENT '流程归属组织（创建时快照）',
  name            VARCHAR(200) NOT NULL COMMENT '流程名称',
  status          VARCHAR(24)  NOT NULL DEFAULT 'RUNNING'
                  COMMENT 'RUNNING/AWAITING_RUBRIC/COMPLETED/FAILED/CANCELLED',
  current_stage   VARCHAR(24)  NOT NULL DEFAULT 'extract'
                  COMMENT 'extract/tender/bid_parse/scoring/report',
  rubric_status   VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT 'pending/confirmed',
  input_json      JSON         NULL COMMENT '创建入参快照',
  state_json      MEDIUMTEXT   NULL COMMENT '五阶段编排状态快照（JSON）',
  error_code      VARCHAR(64)  NULL,
  error_message   VARCHAR(512) NULL,
  created_by      VARCHAR(64)  NULL,
  created_by_role VARCHAR(24)  NULL,
  created_by_name VARCHAR(128) NULL,
  cancelled_by    VARCHAR(64)  NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  started_at      DATETIME(3)  NULL,
  finished_at     DATETIME(3)  NULL,
  PRIMARY KEY (flow_id),
  KEY idx_flow_project (tenant_id, project_id, created_at),
  KEY idx_flow_status (tenant_id, status)
) COMMENT '标书评标流程编排实例';

CREATE TABLE IF NOT EXISTS bid_eval_flow_event (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  event_id      CHAR(26)     NOT NULL,
  flow_id       CHAR(26)     NOT NULL,
  tenant_id     VARCHAR(26)  NOT NULL,
  stage         VARCHAR(24)  NULL,
  step          VARCHAR(64)  NULL,
  agent_profile VARCHAR(64)  NULL,
  task_id       CHAR(26)     NULL COMMENT '对应 BBMG 数字员工任务 ID',
  type          VARCHAR(32)  NOT NULL
                COMMENT 'STAGE_STARTED/STEP_STARTED/STEP_COMPLETED/STEP_FAILED/RUBRIC_AWAITING_CONFIRM/RUBRIC_CONFIRMED/FLOW_COMPLETED/FLOW_FAILED/FLOW_CANCELLED',
  status        VARCHAR(16)  NULL COMMENT 'info/ok/failed',
  message       VARCHAR(512) NULL,
  payload       JSON         NULL,
  at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_flow_event_id (event_id),
  KEY idx_flow_event_flow (flow_id, id)
) COMMENT '评标流程事件轨迹';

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

-- 标书撰写（与 db/migrations/20261222_bid_writing.sql 保持一致）
CREATE TABLE IF NOT EXISTS bid_writing_draft (
  draft_id        VARCHAR(32)  NOT NULL COMMENT '草稿主键',
  tenant_id       VARCHAR(26)  NOT NULL,
  project_id      VARCHAR(32)  NOT NULL,
  subject         VARCHAR(255) NOT NULL COMMENT '投标人全称',
  title           VARCHAR(255) NOT NULL COMMENT '标书标题',
  status          VARCHAR(20)  NOT NULL DEFAULT 'draft' COMMENT 'draft/generating/ready',
  outline_source  VARCHAR(32)  NOT NULL DEFAULT 'fallback' COMMENT 'tender_format/user_confirmed/fallback',
  outline_notes   VARCHAR(1024) NULL COMMENT '目录识别说明与待人工确认事项',
  created_by      VARCHAR(64)  NULL,
  created_by_name VARCHAR(128) NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (draft_id),
  UNIQUE KEY uk_writing_draft_subject (tenant_id, project_id, subject),
  KEY idx_writing_draft_project (tenant_id, project_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='标书撰写草稿（按项目+投标人）';
CREATE TABLE IF NOT EXISTS bid_writing_fact (
  fact_id    VARCHAR(32)  NOT NULL COMMENT '事实主键',
  draft_id   VARCHAR(32)  NOT NULL,
  tenant_id  VARCHAR(26)  NOT NULL,
  project_id VARCHAR(32)  NOT NULL,
  fact_key   VARCHAR(64)  NOT NULL COMMENT '事实键：project_name/bidder_name 等',
  fact_label VARCHAR(128) NOT NULL COMMENT '事实名称',
  fact_value VARCHAR(1024) NULL COMMENT '确认后的值',
  status     VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT 'pending/confirmed/ignored',
  source     VARCHAR(255) NULL COMMENT '来源说明',
  updated_by VARCHAR(64)  NULL,
  updated_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (fact_id),
  UNIQUE KEY uk_writing_fact_key (draft_id, fact_key),
  KEY idx_writing_fact_draft (draft_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='标书撰写事实确认表（未确认事实作为生成门禁）';
CREATE TABLE IF NOT EXISTS bid_writing_chapter (
  chapter_id         VARCHAR(32)   NOT NULL COMMENT '章节主键',
  draft_id           VARCHAR(32)   NOT NULL,
  tenant_id          VARCHAR(26)   NOT NULL,
  project_id         VARCHAR(32)   NOT NULL,
  chapter_no         INT           NOT NULL DEFAULT 0 COMMENT '章节序号（1 起）',
  title              VARCHAR(255)  NOT NULL COMMENT '章节标题',
  chapter_type       VARCHAR(24)   NOT NULL DEFAULT 'locked_outline'
                     COMMENT 'locked_template 原文格式章 / locked_outline 扩写章',
  sort_order         INT           NOT NULL DEFAULT 0,
  status             VARCHAR(20)   NOT NULL DEFAULT 'planned' COMMENT 'planned/generated',
  target_words       INT           NOT NULL DEFAULT 0,
  brief              VARCHAR(1024) NULL COMMENT '本章写作要点/来源说明',
  template_source    MEDIUMTEXT    NULL COMMENT '招标文件原文格式章正文（模板章原文复制）',
  template_locator   VARCHAR(512)  NULL COMMENT '格式章来源定位',
  current_version_id VARCHAR(32)   NULL,
  needs_review       TINYINT(1)    NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (chapter_id),
  KEY idx_writing_chapter_draft (draft_id, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='标书撰写章节（目录标题与顺序按招标文件锁定）';
CREATE TABLE IF NOT EXISTS bid_writing_chapter_version (
  version_id     VARCHAR(32)  NOT NULL COMMENT '版本主键',
  chapter_id     VARCHAR(32)  NOT NULL,
  draft_id       VARCHAR(32)  NOT NULL,
  tenant_id      VARCHAR(26)  NOT NULL,
  project_id     VARCHAR(32)  NOT NULL,
  version_no     INT          NOT NULL COMMENT '章节内递增版本号',
  content        MEDIUMTEXT   NOT NULL COMMENT 'Markdown 章节正文',
  word_count     INT          NOT NULL DEFAULT 0 COMMENT '中文字符/词估算字数',
  evidence_json  MEDIUMTEXT   NULL COMMENT '生成时引用的证据包/模型信息（JSON）',
  change_source  VARCHAR(24)  NOT NULL DEFAULT 'generated'
                 COMMENT 'generated/manual_edit/rewrite/restore/template',
  instruction    VARCHAR(512) NULL COMMENT '改写/编辑说明',
  model_summary  VARCHAR(255) NULL COMMENT '模型服务商/模型名（不含密钥）',
  created_by     VARCHAR(64)  NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (version_id),
  UNIQUE KEY uk_writing_chapter_version (chapter_id, version_no),
  KEY idx_writing_version_draft (draft_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='标书章节版本（每次生成/编辑/还原新增版本）';
CREATE TABLE IF NOT EXISTS bid_writing_issue (
  issue_id    VARCHAR(32)  NOT NULL COMMENT '问题主键',
  draft_id    VARCHAR(32)  NOT NULL,
  chapter_id  VARCHAR(32)  NULL,
  tenant_id   VARCHAR(26)  NOT NULL,
  project_id  VARCHAR(32)  NOT NULL,
  issue_type  VARCHAR(32)  NOT NULL COMMENT 'fact_missing/term/placeholder/word_count/uncovered_clause',
  severity    VARCHAR(16)  NOT NULL DEFAULT 'MEDIUM' COMMENT 'HIGH/MEDIUM/LOW',
  issue_text  VARCHAR(1024) NOT NULL,
  evidence    VARCHAR(512) NULL,
  status      VARCHAR(16)  NOT NULL DEFAULT 'open',
  created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (issue_id),
  KEY idx_writing_issue_draft (draft_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='标书一致性检查问题（每次检查整批替换）';

-- 供应商内部资料库与资质台账（与 db/migrations/20261223_bid_supplier_materials.sql 一致）
SET @has_supplier_subject := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'supplier_subject'
);
SET @sql_supplier_subject := IF(@has_supplier_subject = 0,
  'ALTER TABLE sys_user ADD COLUMN supplier_subject VARCHAR(255) NULL COMMENT ''供应商账号绑定的投标人主体全称（资料库隔离键）'' AFTER project_id',
  'SELECT 1');
PREPARE stmt FROM @sql_supplier_subject;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS bid_document_task (
  tenant_id   CHAR(26)     NOT NULL,
  project_id  CHAR(26)     NOT NULL,
  document_id CHAR(26)     NOT NULL,
  task_id     CHAR(26)     NOT NULL,
  created_by  VARCHAR(26)  NULL COMMENT '创建任务时的上传人/发起人',
  created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (document_id, task_id),
  KEY idx_bdt_task (task_id),
  KEY idx_bdt_doc_time (tenant_id, project_id, document_id, created_at)
) COMMENT '项目文件与 AI 分析任务关联';

CREATE TABLE IF NOT EXISTS supplier_material_doc (
  material_id        VARCHAR(32)  NOT NULL COMMENT '内部资料主键',
  tenant_id          VARCHAR(26)  NOT NULL,
  supplier_subject   VARCHAR(255) NOT NULL COMMENT '投标人全称（主体隔离键）',
  material_type      VARCHAR(32)  NOT NULL DEFAULT 'other',
  title              VARCHAR(255) NOT NULL,
  filename           VARCHAR(255) NOT NULL,
  content_type       VARCHAR(128) NOT NULL,
  size_bytes         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  sha256             CHAR(64)     NULL,
  storage_key        VARCHAR(512) NOT NULL,
  parse_status       VARCHAR(16)  NOT NULL DEFAULT 'PARSING',
  parse_error        VARCHAR(255) NULL,
  parsed_text        MEDIUMTEXT   NULL,
  page_count         INT          NULL,
  chunk_count        INT          NOT NULL DEFAULT 0,
  kb_document_id     VARCHAR(128) NULL,
  kb_knowledgebase_id VARCHAR(128) NULL,
  kb_project_id      VARCHAR(128) NULL,
  kb_sync_status     VARCHAR(20)  NOT NULL DEFAULT 'UNREGISTERED',
  created_by         VARCHAR(64)  NULL,
  created_by_name    VARCHAR(128) NULL,
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (material_id),
  KEY idx_supplier_material_subject (tenant_id, supplier_subject, created_at),
  KEY idx_supplier_material_type (tenant_id, supplier_subject, material_type),
  KEY idx_supplier_material_kb (tenant_id, kb_document_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='供应商内部资料（按租户+投标人主体隔离）';

CREATE TABLE IF NOT EXISTS supplier_material_chunk (
  chunk_id          VARCHAR(32)  NOT NULL,
  material_id       VARCHAR(32)  NOT NULL,
  tenant_id         VARCHAR(26)  NOT NULL,
  supplier_subject  VARCHAR(255) NOT NULL,
  seq               INT          NOT NULL DEFAULT 0,
  kind              VARCHAR(16)  NULL,
  locator           VARCHAR(512) NULL,
  text              TEXT         NOT NULL,
  char_count        INT          NOT NULL DEFAULT 0,
  PRIMARY KEY (chunk_id),
  KEY idx_supplier_chunk_material (material_id, seq),
  KEY idx_supplier_chunk_subject (tenant_id, supplier_subject)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='供应商内部资料解析文本块';

CREATE TABLE IF NOT EXISTS supplier_qualification (
  qualification_id  VARCHAR(32)  NOT NULL,
  tenant_id         VARCHAR(26)  NOT NULL,
  supplier_subject  VARCHAR(255) NOT NULL,
  material_type     VARCHAR(32)  NOT NULL DEFAULT 'qualification',
  name              VARCHAR(255) NOT NULL,
  cert_no           VARCHAR(128) NULL,
  issuer            VARCHAR(255) NULL,
  level_or_scope    VARCHAR(255) NULL,
  valid_from        DATE         NULL,
  valid_to          DATE         NULL,
  status            VARCHAR(16)  NOT NULL DEFAULT 'active',
  source_material_id VARCHAR(32) NULL,
  asset_id          VARCHAR(32)  NULL,
  fields_json       TEXT         NULL,
  verified_by       VARCHAR(64)  NULL,
  verified_at       DATETIME(3)  NULL,
  created_by        VARCHAR(64)  NULL,
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (qualification_id),
  KEY idx_supplier_qual_subject (tenant_id, supplier_subject, material_type),
  KEY idx_supplier_qual_status (tenant_id, supplier_subject, status),
  KEY idx_supplier_qual_material (source_material_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='供应商资质/资信/业绩台账（结构化，作为标书证据）';
-- 视频解析与多模态知识管理（INLOE 独立模块）
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
-- 口径：资产/转写/关键帧/解析结论/人工复核/混合切片/千帆同步包全部按 tenant_id 隔离，
--       org_id 继承上传人主组织用于组织级数据权限，视频与派生知识共用同一可见范围。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS video_asset (
  asset_id           VARCHAR(32)  NOT NULL COMMENT '视频资产主键',
  tenant_id          VARCHAR(26)  NOT NULL,
  project_id         VARCHAR(26)  NOT NULL DEFAULT 'project_001',
  org_id             VARCHAR(32)  NULL COMMENT '归属组织（权限继承键，空按根组织）',
  title              VARCHAR(255) NOT NULL COMMENT '标题',
  description        VARCHAR(1000) NULL,
  category           VARCHAR(32)  NOT NULL DEFAULT 'other'
                     COMMENT 'meeting 会议 / training 培训 / presentation 宣讲 / other 其他',
  tags_json          TEXT         NULL COMMENT '标签 JSON 数组',
  classification     VARCHAR(16)  NOT NULL DEFAULT 'internal'
                     COMMENT 'public 公开 / internal 内部 / restricted 机密（仅管理员/分析员/上传人可见）',
  filename           VARCHAR(255) NOT NULL,
  content_type       VARCHAR(128) NOT NULL,
  size_bytes         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  duration_seconds   INT          NULL COMMENT '时长（秒）',
  width              INT          NULL,
  height             INT          NULL,
  sha256             CHAR(64)     NULL,
  storage_key        VARCHAR(512) NOT NULL COMMENT '原始视频对象键',
  subtitle_key       VARCHAR(512) NULL COMMENT '可选旁路字幕对象键（SRT/VTT/TXT）',
  subtitle_filename  VARCHAR(255) NULL,
  status             VARCHAR(20)  NOT NULL DEFAULT 'UPLOADING'
                     COMMENT 'UPLOADING 待上传 / UPLOADED 已上传 / QUEUED 排队 / PROCESSING 解析中 / READY 就绪 / FAILED 失败',
  error_code         VARCHAR(64)  NULL,
  error_message      VARCHAR(500) NULL,
  language           VARCHAR(16)  NOT NULL DEFAULT 'zh',
  owner_id           VARCHAR(64)  NULL,
  owner_name         VARCHAR(128) NULL,
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (asset_id),
  KEY idx_video_asset_tenant (tenant_id, created_at),
  KEY idx_video_asset_org (tenant_id, org_id, status),
  KEY idx_video_asset_status (tenant_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='视频资产台账（上传/分类/标签/密级/状态/播放对象键）';

CREATE TABLE IF NOT EXISTS video_job (
  job_id          VARCHAR(32)  NOT NULL COMMENT '解析作业主键',
  asset_id        VARCHAR(32)  NOT NULL,
  tenant_id       VARCHAR(26)  NOT NULL,
  stage           VARCHAR(24)  NOT NULL DEFAULT 'INGEST'
                  COMMENT 'INGEST/TRANSCODE/TRANSCRIBE/VISION/ANALYZE/INDEX/DONE',
  status          VARCHAR(16)  NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/SUCCEEDED/FAILED',
  progress        TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0..100',
  message         VARCHAR(500) NULL,
  error_code      VARCHAR(64)  NULL,
  error_message   VARCHAR(500) NULL,
  started_at      DATETIME(3)  NULL,
  finished_at     DATETIME(3)  NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (job_id),
  KEY idx_video_job_asset (asset_id, created_at),
  KEY idx_video_job_status (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='视频解析作业（阶段/进度/错误，支持重启恢复）';

CREATE TABLE IF NOT EXISTS video_transcript_segment (
  segment_id      VARCHAR(32)  NOT NULL COMMENT '转写片段主键',
  asset_id        VARCHAR(32)  NOT NULL,
  tenant_id       VARCHAR(26)  NOT NULL,
  seq             INT          NOT NULL DEFAULT 0,
  start_ms        INT          NOT NULL DEFAULT 0,
  end_ms          INT          NOT NULL DEFAULT 0,
  speaker         VARCHAR(64)  NULL COMMENT '说话人',
  text            TEXT         NOT NULL,
  source          VARCHAR(16)  NOT NULL DEFAULT 'ASR' COMMENT 'ASR/SIDECAR/MOCK',
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (segment_id),
  KEY idx_video_seg_asset (asset_id, seq),
  KEY idx_video_seg_time (asset_id, start_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='带时间戳与说话人的转写片段';

CREATE TABLE IF NOT EXISTS video_keyframe (
  keyframe_id      VARCHAR(32)  NOT NULL COMMENT '关键帧主键',
  asset_id         VARCHAR(32)  NOT NULL,
  tenant_id        VARCHAR(26)  NOT NULL,
  seq              INT          NOT NULL DEFAULT 0,
  time_ms          INT          NOT NULL DEFAULT 0,
  image_key        VARCHAR(512) NULL COMMENT '关键帧图片对象键',
  ocr_text         TEXT         NULL COMMENT 'OCR/PPT 文本',
  caption          TEXT         NULL COMMENT 'VLM 画面理解',
  scene_label      VARCHAR(128) NULL COMMENT '画面标签（如 PPT 标题）',
  source           VARCHAR(24)  NOT NULL DEFAULT 'MOCK' COMMENT 'FFMPEG/OCR/VLM/MOCK',
  created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (keyframe_id),
  KEY idx_video_frame_asset (asset_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='关键帧（OCR/PPT 文本/画面理解）';

CREATE TABLE IF NOT EXISTS video_analysis (
  asset_id          VARCHAR(32)  NOT NULL COMMENT '每个资产保留一份当前解析结论',
  tenant_id         VARCHAR(26)  NOT NULL,
  kind              VARCHAR(16)  NOT NULL DEFAULT 'GENERAL' COMMENT 'MEETING/TRAINING/GENERAL',
  summary           TEXT         NULL,
  topics_json       MEDIUMTEXT   NULL COMMENT '[{title,summary,startMs}]',
  chapters_json     MEDIUMTEXT   NULL COMMENT '[{title,summary,startMs,endMs}]',
  knowledge_points_json MEDIUMTEXT NULL COMMENT '[{title,detail,startMs}]',
  actions_json      MEDIUMTEXT   NULL COMMENT '[{item,owner,dueDate,startMs}]',
  decisions_json    MEDIUMTEXT   NULL COMMENT '[{decision,startMs}]',
  key_clips_json    MEDIUMTEXT   NULL COMMENT '[{title,startMs,endMs,reason}]',
  quiz_json         MEDIUMTEXT   NULL COMMENT '[{question,options[],answer,explanation,startMs}]',
  generator         VARCHAR(32)  NOT NULL DEFAULT 'EXTRACTIVE' COMMENT 'EXTRACTIVE / LLM',
  model_provider_id VARCHAR(40)  NULL,
  model             VARCHAR(64)  NULL,
  prompt_version    VARCHAR(40)  NULL,
  status            VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT 待复核 / CONFIRMED 已确认',
  manual_revision   INT          NOT NULL DEFAULT 0 COMMENT '人工修订次数',
  reviewed_by       VARCHAR(64)  NULL,
  reviewed_by_name  VARCHAR(128) NULL,
  reviewed_at       DATETIME(3)  NULL,
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (asset_id),
  KEY idx_video_analysis_tenant (tenant_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='会议/培训智能解析结论（摘要/主题/决定/行动项/章节/知识点/金句片段/测验）';

CREATE TABLE IF NOT EXISTS video_review (
  review_id      VARCHAR(32)  NOT NULL COMMENT '复核记录主键',
  asset_id       VARCHAR(32)  NOT NULL,
  tenant_id      VARCHAR(26)  NOT NULL,
  action         VARCHAR(16)  NOT NULL COMMENT 'SAVE 人工修订 / CONFIRM 确认结论',
  comment        VARCHAR(500) NULL,
  actor_id       VARCHAR(64)  NULL,
  actor_name     VARCHAR(128) NULL,
  snapshot_json  MEDIUMTEXT   NULL COMMENT '动作后的结论快照',
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (review_id),
  KEY idx_video_review_asset (asset_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='解析结论人工复核记录（审计可追溯）';

CREATE TABLE IF NOT EXISTS video_knowledge_chunk (
  chunk_id          VARCHAR(32)  NOT NULL COMMENT '知识切片主键',
  asset_id          VARCHAR(32)  NOT NULL,
  tenant_id         VARCHAR(26)  NOT NULL,
  org_id            VARCHAR(32)  NULL,
  seq               INT          NOT NULL DEFAULT 0,
  kind              VARCHAR(16)  NOT NULL DEFAULT 'TIME'
                    COMMENT 'CHAPTER 章节 / SEMANTIC 语义 / SPEAKER 说话人 / TIME 时间窗',
  title             VARCHAR(255) NULL,
  text              TEXT         NOT NULL,
  char_count        INT          NOT NULL DEFAULT 0,
  start_ms          INT          NOT NULL DEFAULT 0,
  end_ms            INT          NOT NULL DEFAULT 0,
  speaker           VARCHAR(64)  NULL,
  keyframe_seq      INT          NULL COMMENT '关联关键帧序号',
  keyframe_time_ms  INT          NULL COMMENT '关联关键帧时间',
  transcript_seq    INT          NULL COMMENT '起始转写片段序号',
  model_version     VARCHAR(64)  NULL COMMENT '生成结论的模型/规则版本',
  manual_revision   INT          NOT NULL DEFAULT 0 COMMENT '继承的结论人工修订次数',
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (chunk_id),
  KEY idx_video_chunk_asset (asset_id, seq),
  KEY idx_video_chunk_org (tenant_id, org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='混合切片（保留 videoId/起止时间/关键帧/转写片段/模型版本/人工修订）';

CREATE TABLE IF NOT EXISTS video_kb_sync (
  sync_id        VARCHAR(32)  NOT NULL COMMENT '同步记录主键',
  asset_id       VARCHAR(32)  NOT NULL,
  tenant_id      VARCHAR(26)  NOT NULL,
  mode           VARCHAR(16)  NOT NULL DEFAULT 'EXPORT' COMMENT 'EXPORT 导出 / PUSH 推送 / REGISTER 登记映射 / QIANFAN 直接写入千帆',
  status         VARCHAR(16)  NOT NULL DEFAULT 'PACKAGED' COMMENT 'PACKAGED 已生成 / PUSHED 已推送 / REGISTERED 已登记 / SYNCED 已写入千帆 / FAILED 失败',
  format         VARCHAR(16)  NOT NULL DEFAULT 'JSONL',
  knowledgebase_id VARCHAR(128) NULL COMMENT '目标千帆知识库 ID',
  document_id    VARCHAR(128) NULL COMMENT '千帆文档 ID（手工登记或推送回执）',
  chunk_count    INT          NOT NULL DEFAULT 0,
  package_key    VARCHAR(512) NULL COMMENT '同步包对象键（JSONL）',
  package_text   MEDIUMTEXT   NULL COMMENT '同步包内容（JSONL，含视频时间点与知识切片）',
  message        VARCHAR(500) NULL,
  created_by     VARCHAR(64)  NULL,
  created_by_name VARCHAR(128) NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (sync_id),
  KEY idx_video_kb_asset (asset_id, created_at),
  KEY idx_video_kb_doc (tenant_id, document_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='千帆知识库同步包/映射登记与切片直接写入记录（8847 OpenAPI CreateChunk/DeleteChunk）';

CREATE TABLE IF NOT EXISTS video_kb_chunk_map (
  map_id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  tenant_id          VARCHAR(26)  NOT NULL,
  asset_id           VARCHAR(32)  NOT NULL,
  sync_id            VARCHAR(32)  NOT NULL COMMENT '产生该映射的同步记录',
  source_chunk_id    VARCHAR(32)  NOT NULL COMMENT 'INLOE 视频知识切片 ID',
  target_kb_id       VARCHAR(128) NOT NULL COMMENT '目标千帆知识库 ID',
  target_document_id VARCHAR(128) NOT NULL COMMENT '千帆承载文档 ID',
  qianfan_chunk_id   VARCHAR(128) NOT NULL COMMENT '千帆切片 ID（用于重同步时清理旧切片）',
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (map_id),
  KEY idx_video_kb_map_asset (tenant_id, asset_id, target_kb_id, target_document_id),
  KEY idx_video_kb_map_sync (sync_id),
  KEY idx_video_kb_map_qianfan (tenant_id, asset_id, qianfan_chunk_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='视频切片到千帆知识库切片的映射（支持重同步幂等清理）';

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

CREATE TABLE IF NOT EXISTS inloe_solution_skill_version (
  id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  tenant_id         VARCHAR(26)  NOT NULL COMMENT '租户 ID',
  template_id       VARCHAR(64)  NOT NULL COMMENT '方案/数字员工模板 ID',
  action            VARCHAR(32)  NOT NULL COMMENT 'create|update|delete|reset|import|restore',
  source_version_id BIGINT UNSIGNED NULL COMMENT '恢复操作的来源版本 ID',
  actor             VARCHAR(64)  NULL COMMENT '操作人',
  note              VARCHAR(255) NULL COMMENT '操作说明',
  snapshot          JSON         NOT NULL COMMENT '操作后的租户覆盖层与自定义技能快照',
  skill_count       INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '快照内技能条目数',
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_solution_skill_version_tenant (tenant_id, template_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数字员工 Skills 覆盖层版本历史';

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

CREATE TABLE IF NOT EXISTS inloe_ledger_contract (
  company                               VARCHAR(16)   NOT NULL COMMENT '公司：信息公司/数科',
  contract_no                           VARCHAR(64)   NOT NULL COMMENT '合同编号',
  contract_name                         VARCHAR(512)  NULL COMMENT '合同名称',
  signing_type                          VARCHAR(32)   NULL COMMENT '签约类型',
  total_amount                          DECIMAL(20,2) NULL COMMENT '合同总金额（元）',
  open_closed_type                      VARCHAR(32)   NULL COMMENT '开闭类型',
  related_transaction                   TINYINT(1)    NULL COMMENT '是否关联交易：1 是 / 0 否',
  income_expense_type                   VARCHAR(16)   NULL COMMENT '收支类型',
  execution_start_date                  DATE          NULL COMMENT '合同执行开始日期',
  execution_end_date                    DATE          NULL COMMENT '合同执行结束日期',
  signing_unit                          VARCHAR(128)  NULL COMMENT '签约单位',
  using_unit                            VARCHAR(128)  NULL COMMENT '使用单位（数科台账）',
  handler                               VARCHAR(64)   NULL COMMENT '经办人',
  handler_unit                          VARCHAR(128)  NULL COMMENT '经办人单位',
  category1                             VARCHAR(128)  NULL COMMENT '合同一级分类',
  category2                             VARCHAR(128)  NULL COMMENT '合同二级分类',
  category3                             VARCHAR(255)  NULL COMMENT '合同三级分类',
  created_date                          DATE          NULL COMMENT '创建时间（日期）',
  contract_status                       VARCHAR(32)   NULL COMMENT '合同状态',
  settlement_method                     VARCHAR(32)   NULL COMMENT '结算方式（主表）',
  counterparty_name                     VARCHAR(255)  NULL COMMENT '相对方名称',
  counterparty_code                     VARCHAR(64)   NULL COMMENT '相对方编码',
  subject_name                          VARCHAR(512)  NULL COMMENT '标的物名称',
  received_amount                       DECIMAL(20,2) NULL COMMENT '已实收金额（元）',
  advance_receipt_total                 DECIMAL(20,2) NULL COMMENT '预收账款总额（元）',
  advance_receipt_balance               DECIMAL(20,2) NULL COMMENT '预收账款余额（元）',
  cumulative_income_amount              DECIMAL(20,2) NULL COMMENT '累计发生（收入）金额（元）',
  remaining_income_settlement_amount    DECIMAL(20,2) NULL COMMENT '剩余应结算（收入）金额（元）（含暂估）',
  cumulative_confirmed_amount           DECIMAL(20,2) NULL COMMENT '累计确认金额（元）',
  remaining_sales_settlement_amount     DECIMAL(20,2) NULL COMMENT '剩余应结算金额（元）（销售不含暂估）',
  cumulative_receivable_amount          DECIMAL(20,2) NULL COMMENT '累计应收金额（元）',
  cumulative_receivable_unreceived_amount DECIMAL(20,2) NULL COMMENT '累计应收未收金额（元）',
  cumulative_invoiced_amount            DECIMAL(20,2) NULL COMMENT '累计开票金额（元）',
  remaining_invoice_amount              DECIMAL(20,2) NULL COMMENT '剩余应开票金额（元）',
  paid_amount                           DECIMAL(20,2) NULL COMMENT '已实付金额（元）',
  advance_payment_total                 DECIMAL(20,2) NULL COMMENT '预付账款总额（元）',
  advance_payment_balance               DECIMAL(20,2) NULL COMMENT '预付账款余额（元）',
  cumulative_expense_amount             DECIMAL(20,2) NULL COMMENT '累计发生（支出）金额（元）',
  remaining_expense_settlement_amount   DECIMAL(20,2) NULL COMMENT '剩余应结算（支出）金额（元）（含暂估）',
  cumulative_payable_amount             DECIMAL(20,2) NULL COMMENT '累计应付金额（元）',
  cumulative_payable_unpaid_amount      DECIMAL(20,2) NULL COMMENT '累计应付未付金额（元）',
  invoiced_unpaid_amount                DECIMAL(20,2) NULL COMMENT '已挂票未付款金额（元）',
  cumulative_invoiced_receipt_amount    DECIMAL(20,2) NULL COMMENT '累计挂票（收票）金额（元）',
  source_file                           VARCHAR(255)  NULL COMMENT '导入来源文件名',
  imported_at                           DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (company, contract_no),
  KEY idx_ledger_contract_no (contract_no),
  KEY idx_ledger_company_status (company, contract_status),
  KEY idx_ledger_company_handler (company, handler),
  KEY idx_ledger_company_counterparty (company, counterparty_name),
  KEY idx_ledger_company_total_amount (company, total_amount),
  KEY idx_ledger_company_start_date (company, execution_start_date),
  KEY idx_ledger_company_end_date (company, execution_end_date),
  KEY idx_ledger_company_created_date (company, created_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='履约统一台账只读明细（信息公司/数科）';

-- 20261232 轻量只读数据中台
-- 轻量只读数据中台元数据与运行审计表（MySQL 8.0，可重复执行）
-- 首期登记 ledger_contract 数据集（物理表 inloe_ledger_contract），
-- 仅允许经营分析数字员工绑定知识库 133ce878-2fc0-41ca-925e-5f26cb40b1c9 访问。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS dh_dataset (
  id                     VARCHAR(64)   NOT NULL COMMENT '数据集编码（对外逻辑名）',
  name                   VARCHAR(128)  NOT NULL COMMENT '数据集名称',
  description            VARCHAR(512)  NULL COMMENT '数据集说明',
  physical_table         VARCHAR(128)  NOT NULL COMMENT '物理表名（仅服务端使用）',
  source_type            VARCHAR(32)   NOT NULL DEFAULT 'MYSQL' COMMENT '数据源类型',
  status                 VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE/DISABLED',
  row_scope_column       VARCHAR(64)   NULL COMMENT '行级范围字段（逻辑字段名，查询必须带 eq/in）',
  allowed_kb_scope_ids   JSON          NULL COMMENT '允许访问的知识库 ID 数组',
  primary_key_columns    JSON          NULL COMMENT '物理主键列数组（用于稳定排序）',
  default_metrics        JSON          NULL COMMENT '默认指标编码数组',
  freshness_at           DATETIME(3)   NULL COMMENT '数据最近导入时间',
  row_count              BIGINT        NOT NULL DEFAULT 0 COMMENT '数据最近导入行数',
  created_by             VARCHAR(64)   NULL COMMENT '创建人',
  updated_by             VARCHAR(64)   NULL COMMENT '更新人',
  created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数据中台数据集定义';

CREATE TABLE IF NOT EXISTS dh_dataset_field (
  dataset_id             VARCHAR(64)   NOT NULL COMMENT '数据集编码',
  field_code             VARCHAR(64)   NOT NULL COMMENT '对外逻辑字段名',
  physical_column        VARCHAR(128)  NULL COMMENT '物理列名；虚拟检索字段为空',
  display_name           VARCHAR(128)  NULL COMMENT '字段中文名',
  data_type              VARCHAR(16)   NOT NULL COMMENT '逻辑类型：string/enum/boolean/decimal/date',
  semantic_type          VARCHAR(64)   NULL COMMENT '语义类型：dimension/metric/search 等',
  unit                   VARCHAR(32)   NULL COMMENT '单位',
  enum_values            JSON          NULL COMMENT '枚举值数组',
  allowed_ops            JSON          NULL COMMENT '允许的过滤操作符数组',
  search_columns         JSON          NULL COMMENT '虚拟 contains 字段对应的物理列数组',
  searchable             TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否可字面检索',
  filterable             TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否可筛选',
  sortable               TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否可排序',
  groupable              TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否可分组',
  aggregatable           TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否可被聚合',
  sensitive_level        VARCHAR(16)   NOT NULL DEFAULT 'PUBLIC' COMMENT '敏感级别：PUBLIC/SENSITIVE',
  synonyms               JSON          NULL COMMENT '同义词数组',
  sort_order             INT           NOT NULL DEFAULT 0 COMMENT '排序序号',
  created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (dataset_id, field_code),
  KEY idx_dhf_dataset_order (dataset_id, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数据中台字段语义元数据';

CREATE TABLE IF NOT EXISTS dh_metric (
  dataset_id             VARCHAR(64)   NOT NULL COMMENT '数据集编码',
  metric_code            VARCHAR(64)   NOT NULL COMMENT '对外指标编码',
  display_name           VARCHAR(128)  NULL COMMENT '指标中文名',
  agg_type               VARCHAR(16)   NOT NULL COMMENT '聚合类型：COUNT/SUM/AVG/MAX/MIN',
  physical_column        VARCHAR(128)  NOT NULL COMMENT '聚合列；COUNT 可为 *',
  unit                   VARCHAR(32)   NULL COMMENT '单位',
  description            VARCHAR(512)  NULL COMMENT '口径说明',
  groupable              TINYINT(1)    NOT NULL DEFAULT 1 COMMENT '是否允许用于分组统计',
  nullable_policy        VARCHAR(128)  NULL COMMENT '空值处理说明',
  sort_order             INT           NOT NULL DEFAULT 0 COMMENT '排序序号',
  created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (dataset_id, metric_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数据中台指标语义元数据';

CREATE TABLE IF NOT EXISTS dh_import_job (
  id                     BIGINT        NOT NULL AUTO_INCREMENT,
  dataset_id             VARCHAR(64)   NOT NULL COMMENT '数据集编码',
  source_file            VARCHAR(255)  NULL COMMENT '来源文件名',
  source_hash            VARCHAR(64)   NULL COMMENT '来源文件 SHA256',
  source_rows            INT           NOT NULL DEFAULT 0 COMMENT '来源行数',
  inserted_rows          INT           NOT NULL DEFAULT 0 COMMENT '新增行数',
  updated_rows           INT           NOT NULL DEFAULT 0 COMMENT '更新行数',
  failed_rows            INT           NOT NULL DEFAULT 0 COMMENT '失败行数',
  status                 VARCHAR(16)   NOT NULL COMMENT '状态：RUNNING/SUCCEEDED/FAILED',
  error_summary          VARCHAR(512)  NULL COMMENT '错误摘要',
  started_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  finished_at            DATETIME(3)   NULL,
  PRIMARY KEY (id),
  KEY idx_dhij_dataset_started (dataset_id, started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数据中台导入任务记录';

CREATE TABLE IF NOT EXISTS dh_dataset_quality (
  id                     BIGINT        NOT NULL AUTO_INCREMENT,
  dataset_id             VARCHAR(64)   NOT NULL COMMENT '数据集编码',
  import_job_id          BIGINT        NULL COMMENT '关联导入任务 ID',
  row_count              BIGINT        NOT NULL DEFAULT 0 COMMENT '导入后总行数',
  duplicate_pk_count     BIGINT        NOT NULL DEFAULT 0 COMMENT '主键重复数',
  null_key_count         BIGINT        NOT NULL DEFAULT 0 COMMENT '关键字段空值数',
  amount_sum             DECIMAL(24,2) NOT NULL DEFAULT 0 COMMENT '合同总金额汇总校验值',
  status                 VARCHAR(16)   NOT NULL COMMENT '状态：PASS/WARN/FAIL',
  detail                 JSON          NULL COMMENT '质量校验明细',
  checked_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_dhq_dataset_checked (dataset_id, checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='数据中台数据集质量校验记录';

-- 数据集：履约台账（保留 freshness_at / row_count，不随元数据重放重置）
INSERT INTO dh_dataset
  (id, name, description, physical_table, source_type, status, row_scope_column,
   allowed_kb_scope_ids, primary_key_columns, default_metrics, created_by, updated_by)
VALUES
  ('ledger_contract', '履约统一台账',
   '信息公司/数科履约统一台账只读明细；支持按公司、状态、金额、日期、关键词、分类筛选与汇总、分组',
   'inloe_ledger_contract', 'MYSQL', 'ACTIVE', 'company',
   JSON_ARRAY('133ce878-2fc0-41ca-925e-5f26cb40b1c9'),
   JSON_ARRAY('contract_no', 'company'),
   JSON_ARRAY('totalAmountSum', 'receivedAmountSum', 'paidAmountSum'),
   'system', 'system')
ON DUPLICATE KEY UPDATE
  name = VALUES(name),
  description = VALUES(description),
  physical_table = VALUES(physical_table),
  source_type = VALUES(source_type),
  status = VALUES(status),
  row_scope_column = VALUES(row_scope_column),
  allowed_kb_scope_ids = VALUES(allowed_kb_scope_ids),
  primary_key_columns = VALUES(primary_key_columns),
  default_metrics = VALUES(default_metrics),
  updated_by = VALUES(updated_by);

-- 字段元数据：44 个物理字段（顺序与旧台账 SELECT 列一致）+ 2 个虚拟检索字段
INSERT INTO dh_dataset_field
  (dataset_id, field_code, physical_column, display_name, data_type, semantic_type, unit,
   enum_values, allowed_ops, search_columns, searchable, filterable, sortable, groupable,
   aggregatable, sensitive_level, synonyms, sort_order)
VALUES
  ('ledger_contract', 'company', 'company', '公司', 'enum', 'dimension', NULL,
   JSON_ARRAY('信息公司', '数科'), JSON_ARRAY('eq', 'in'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 1),
  ('ledger_contract', 'contractNo', 'contract_no', '合同编号', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 1, 0, 0, 'PUBLIC', JSON_ARRAY('合同号'), 2),
  ('ledger_contract', 'contractName', 'contract_name', '合同名称', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 1, 0, 0, 'PUBLIC', NULL, 3),
  ('ledger_contract', 'signingType', 'signing_type', '签约类型', 'enum', 'dimension', NULL,
   JSON_ARRAY('采购及采购框架', '销售合同', '销售框架', '非采非销'),
   JSON_ARRAY('eq', 'in'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 4),
  ('ledger_contract', 'totalAmount', 'total_amount', '合同总金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 5),
  ('ledger_contract', 'openClosedType', 'open_closed_type', '开闭类型', 'enum', 'dimension', NULL,
   JSON_ARRAY('开口合同', '闭口合同'), JSON_ARRAY('eq', 'in'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 6),
  ('ledger_contract', 'relatedTransaction', 'related_transaction', '是否关联交易', 'boolean', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 7),
  ('ledger_contract', 'incomeExpenseType', 'income_expense_type', '收支类型', 'enum', 'dimension', NULL,
   JSON_ARRAY('不涉及', '支出', '收入'), JSON_ARRAY('eq', 'in'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 8),
  ('ledger_contract', 'executionStartDate', 'execution_start_date', '合同执行开始日期', 'date', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 1, 0, 'PUBLIC', NULL, 9),
  ('ledger_contract', 'executionEndDate', 'execution_end_date', '合同执行结束日期', 'date', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 1, 0, 'PUBLIC', NULL, 10),
  ('ledger_contract', 'signingUnit', 'signing_unit', '签约单位', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 11),
  ('ledger_contract', 'usingUnit', 'using_unit', '使用单位', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 12),
  ('ledger_contract', 'handler', 'handler', '经办人', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 13),
  ('ledger_contract', 'handlerUnit', 'handler_unit', '经办人单位', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 14),
  ('ledger_contract', 'category1', 'category1', '合同一级分类', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 0, 1, 0, 'PUBLIC', NULL, 15),
  ('ledger_contract', 'category2', 'category2', '合同二级分类', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 0, 1, 0, 'PUBLIC', NULL, 16),
  ('ledger_contract', 'category3', 'category3', '合同三级分类', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 0, 1, 0, 'PUBLIC', NULL, 17),
  ('ledger_contract', 'createdDate', 'created_date', '创建日期', 'date', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 1, 0, 'PUBLIC', NULL, 18),
  ('ledger_contract', 'contractStatus', 'contract_status', '合同状态', 'enum', 'dimension', NULL,
   JSON_ARRAY('履约中', '履约完成', '履约延期', '履约延期完成', '履约未开始', '已签署', '已解除'),
   JSON_ARRAY('eq', 'in'), NULL, 0, 1, 1, 1, 0, 'PUBLIC', NULL, 19),
  ('ledger_contract', 'settlementMethod', 'settlement_method', '结算方式', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 20),
  ('ledger_contract', 'counterpartyName', 'counterparty_name', '相对方名称', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 1, 1, 0, 'PUBLIC', NULL, 21),
  ('ledger_contract', 'counterpartyCode', 'counterparty_code', '相对方编码', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 1, 1, 0, 'PUBLIC', NULL, 22),
  ('ledger_contract', 'subjectName', 'subject_name', '标的物名称', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 1, 1, 0, 0, 0, 'PUBLIC', NULL, 23),
  ('ledger_contract', 'receivedAmount', 'received_amount', '已实收金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 24),
  ('ledger_contract', 'advanceReceiptTotal', 'advance_receipt_total', '预收账款总额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 25),
  ('ledger_contract', 'advanceReceiptBalance', 'advance_receipt_balance', '预收账款余额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 26),
  ('ledger_contract', 'cumulativeIncomeAmount', 'cumulative_income_amount', '累计发生（收入）金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 27),
  ('ledger_contract', 'remainingIncomeSettlementAmount', 'remaining_income_settlement_amount', '剩余应结算（收入）金额（含暂估）', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 28),
  ('ledger_contract', 'cumulativeConfirmedAmount', 'cumulative_confirmed_amount', '累计确认金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 29),
  ('ledger_contract', 'remainingSalesSettlementAmount', 'remaining_sales_settlement_amount', '剩余应结算金额（销售不含暂估）', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 30),
  ('ledger_contract', 'cumulativeReceivableAmount', 'cumulative_receivable_amount', '累计应收金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 31),
  ('ledger_contract', 'cumulativeReceivableUnreceivedAmount', 'cumulative_receivable_unreceived_amount', '累计应收未收金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 32),
  ('ledger_contract', 'cumulativeInvoicedAmount', 'cumulative_invoiced_amount', '累计开票金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 33),
  ('ledger_contract', 'remainingInvoiceAmount', 'remaining_invoice_amount', '剩余应开票金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 34),
  ('ledger_contract', 'paidAmount', 'paid_amount', '已实付金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 35),
  ('ledger_contract', 'advancePaymentTotal', 'advance_payment_total', '预付账款总额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 36),
  ('ledger_contract', 'advancePaymentBalance', 'advance_payment_balance', '预付账款余额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 37),
  ('ledger_contract', 'cumulativeExpenseAmount', 'cumulative_expense_amount', '累计发生（支出）金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 38),
  ('ledger_contract', 'remainingExpenseSettlementAmount', 'remaining_expense_settlement_amount', '剩余应结算（支出）金额（含暂估）', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 39),
  ('ledger_contract', 'cumulativePayableAmount', 'cumulative_payable_amount', '累计应付金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 40),
  ('ledger_contract', 'cumulativePayableUnpaidAmount', 'cumulative_payable_unpaid_amount', '累计应付未付金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 41),
  ('ledger_contract', 'invoicedUnpaidAmount', 'invoiced_unpaid_amount', '已挂票未付款金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 42),
  ('ledger_contract', 'cumulativeInvoicedReceiptAmount', 'cumulative_invoiced_receipt_amount', '累计挂票（收票）金额', 'decimal', 'metric', '元',
   NULL, JSON_ARRAY('eq', 'gte', 'lte', 'between'), NULL, 0, 1, 1, 0, 1, 'PUBLIC', NULL, 43),
  ('ledger_contract', 'sourceFile', 'source_file', '导入来源文件名', 'string', 'dimension', NULL,
   NULL, JSON_ARRAY('eq', 'in', 'contains'), NULL, 0, 1, 0, 1, 0, 'PUBLIC', NULL, 44),
  ('ledger_contract', 'keyword', NULL, '关键词', 'string', 'search', NULL,
   NULL, JSON_ARRAY('contains'), JSON_ARRAY('contract_no', 'contract_name', 'counterparty_name', 'counterparty_code', 'subject_name'),
   1, 1, 0, 0, 0, 'PUBLIC', NULL, 45),
  ('ledger_contract', 'category', NULL, '合同分类', 'string', 'search', NULL,
   NULL, JSON_ARRAY('contains'), JSON_ARRAY('category1', 'category2', 'category3'),
   1, 1, 0, 0, 0, 'PUBLIC', NULL, 46)
ON DUPLICATE KEY UPDATE
  physical_column = VALUES(physical_column),
  display_name = VALUES(display_name),
  data_type = VALUES(data_type),
  semantic_type = VALUES(semantic_type),
  unit = VALUES(unit),
  enum_values = VALUES(enum_values),
  allowed_ops = VALUES(allowed_ops),
  search_columns = VALUES(search_columns),
  searchable = VALUES(searchable),
  filterable = VALUES(filterable),
  sortable = VALUES(sortable),
  groupable = VALUES(groupable),
  aggregatable = VALUES(aggregatable),
  sensitive_level = VALUES(sensitive_level),
  synonyms = VALUES(synonyms),
  sort_order = VALUES(sort_order);

INSERT INTO dh_metric
  (dataset_id, metric_code, display_name, agg_type, physical_column, unit, description,
   groupable, nullable_policy, sort_order)
VALUES
  ('ledger_contract', 'totalCount', '总行数', 'COUNT', '*', '条', '命中筛选条件的明细总行数',
   1, '按 COUNT(*) 统计', 1),
  ('ledger_contract', 'totalAmountSum', '合同总金额合计', 'SUM', 'total_amount', '元', '合同总金额求和',
   1, 'COALESCE 空值按 0 计', 2),
  ('ledger_contract', 'receivedAmountSum', '已实收金额合计', 'SUM', 'received_amount', '元', '已实收金额求和',
   1, 'COALESCE 空值按 0 计', 3),
  ('ledger_contract', 'paidAmountSum', '已实付金额合计', 'SUM', 'paid_amount', '元', '已实付金额求和',
   1, 'COALESCE 空值按 0 计', 4)
ON DUPLICATE KEY UPDATE
  display_name = VALUES(display_name),
  agg_type = VALUES(agg_type),
  physical_column = VALUES(physical_column),
  unit = VALUES(unit),
  description = VALUES(description),
  groupable = VALUES(groupable),
  nullable_policy = VALUES(nullable_policy),
  sort_order = VALUES(sort_order);
