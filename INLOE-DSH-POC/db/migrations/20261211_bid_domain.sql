-- B0-1 招投标业务域表（Java 直接移植 zc bid 引擎）
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
-- 口径与 zc-mcp-gateway 的六对象对齐：document / block / clause / finding / artifact。
-- 约定：全部业务表带 tenant_id；不建外键，关联靠索引与服务层校验（与既有 bid_* 表一致）。

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1) bid_document 扩列：文件类型、投标人、解析状态
-- ---------------------------------------------------------------------------

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'kind'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT ''tender'' COMMENT ''tender/addendum/clarify/bid/boq/other'' AFTER filename',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'subject'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN subject VARCHAR(255) NULL COMMENT ''投标人全称（kind=bid/boq）'' AFTER kind',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_document' AND COLUMN_NAME = 'parse_status'
);
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE bid_document ADD COLUMN parse_status VARCHAR(16) NULL COMMENT ''STORED/PARSING/PARSED/FAILED'' AFTER status',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_document' AND INDEX_NAME = 'idx_document_kind'
);
SET @ddl := IF(@has_idx = 0,
  'ALTER TABLE bid_document ADD KEY idx_document_kind (tenant_id, project_id, kind)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 2) 文本块：解析层产物，段落/表格行/标题按文档流编号，是原文定位与查重的最小单元
-- ---------------------------------------------------------------------------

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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='文档文本块（原文定位最小单元）';

-- ---------------------------------------------------------------------------
-- 3) 条款：十类归口后的最小审查单元，携带 chapter/section/page/locator 溯源坐标
-- ---------------------------------------------------------------------------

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
  enabled      TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否纳入审查与导出（项目级启停）',
  seq          INT          NULL COMMENT '条款在文档内的顺序',
  method       VARCHAR(16)  NOT NULL DEFAULT 'rule' COMMENT 'rule/llm_assist/manual',
  rule_ref     VARCHAR(512) NULL COMMENT '命中的规则与锚点说明',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (clause_id),
  KEY idx_clause_project (tenant_id, project_id, category, enabled),
  KEY idx_clause_theme (tenant_id, project_id, theme),
  KEY idx_clause_doc (document_id, category)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='招标要求条款（十类归口）';

-- ---------------------------------------------------------------------------
-- 4) 结论：一次审查/核查的产出，五档 verdict + 证据四要素
--    只增不改历史：整改走 status + 新记录，人工复核不回删。
-- ---------------------------------------------------------------------------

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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='审查/核查结论（五档 + 证据四要素）';

-- ---------------------------------------------------------------------------
-- 5) 产物：Excel 分派清单 / Word 解读报告，内容存对象存储，表内只留句柄与校验值
-- ---------------------------------------------------------------------------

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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='导出产物（分派清单/解读报告）';
