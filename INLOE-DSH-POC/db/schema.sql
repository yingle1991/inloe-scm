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
  KEY idx_finding_subject (tenant_id, project_id, subject)
) COMMENT '审查/核查结论（五档 + 证据四要素）';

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
  enabled        TINYINT(1)   NOT NULL DEFAULT 1,
  created_by     VARCHAR(64)  NOT NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by     VARCHAR(64)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, provider_id),
  KEY idx_model_provider_default (tenant_id, is_default, enabled)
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
