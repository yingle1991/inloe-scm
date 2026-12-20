-- 供应商内部资料库与资质台账（一期：文本资料解析 + 结构化资质 + 千帆映射登记）
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS supplier_material_doc (
  material_id        VARCHAR(32)  NOT NULL COMMENT '内部资料主键',
  tenant_id          VARCHAR(26)  NOT NULL,
  supplier_subject   VARCHAR(255) NOT NULL COMMENT '投标人全称（主体隔离键）',
  material_type      VARCHAR(32)  NOT NULL DEFAULT 'other'
                     COMMENT 'license/qualification/credit/certification/performance/personnel/finance/other',
  title              VARCHAR(255) NOT NULL COMMENT '资料标题',
  filename           VARCHAR(255) NOT NULL COMMENT '原始文件名',
  content_type       VARCHAR(128) NOT NULL,
  size_bytes         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  sha256             CHAR(64)     NULL,
  storage_key        VARCHAR(512) NOT NULL COMMENT '对象存储键（供应商域）',
  parse_status       VARCHAR(16)  NOT NULL DEFAULT 'PARSING' COMMENT 'PARSING/PARSED/FAILED',
  parse_error        VARCHAR(255) NULL,
  parsed_text        MEDIUMTEXT   NULL COMMENT '解析后的纯文本（便于预览与检索）',
  page_count         INT          NULL,
  chunk_count        INT          NOT NULL DEFAULT 0,
  kb_document_id     VARCHAR(128) NULL COMMENT '千帆知识库文档 ID（一期手工登记映射）',
  kb_knowledgebase_id VARCHAR(128) NULL COMMENT '千帆知识库 ID',
  kb_project_id      VARCHAR(128) NULL COMMENT '千帆项目 ID',
  kb_sync_status     VARCHAR(20)  NOT NULL DEFAULT 'UNREGISTERED'
                     COMMENT 'UNREGISTERED/REGISTERED/PENDING/FAILED',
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
  chunk_id          VARCHAR(32)  NOT NULL COMMENT '文本块主键',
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
  qualification_id  VARCHAR(32)  NOT NULL COMMENT '资质主键',
  tenant_id         VARCHAR(26)  NOT NULL,
  supplier_subject  VARCHAR(255) NOT NULL COMMENT '投标人全称（主体隔离键）',
  material_type     VARCHAR(32)  NOT NULL DEFAULT 'qualification'
                    COMMENT 'license/qualification/credit/certification/performance/personnel/finance/other',
  name              VARCHAR(255) NOT NULL COMMENT '资质/证书/业绩名称',
  cert_no           VARCHAR(128) NULL COMMENT '证书编号',
  issuer            VARCHAR(255) NULL COMMENT '发证机关',
  level_or_scope    VARCHAR(255) NULL COMMENT '等级/范围',
  valid_from        DATE         NULL,
  valid_to          DATE         NULL,
  status            VARCHAR(16)  NOT NULL DEFAULT 'active'
                    COMMENT 'active/expired/revoked/draft',
  source_material_id VARCHAR(32) NULL COMMENT '关联内部资料 supplier_material_doc.material_id',
  asset_id          VARCHAR(32)  NULL COMMENT '证书图片资产 ID（二期预留）',
  fields_json       TEXT         NULL COMMENT '扩展字段（JSON，保留招标加分项）',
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

SET @has_col := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = 'inloe' AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'supplier_subject'
);
SET @sql := IF(@has_col = 0,
  'ALTER TABLE sys_user ADD COLUMN supplier_subject VARCHAR(255) NULL COMMENT ''供应商账号绑定的投标人主体全称（资料库隔离键）'' AFTER project_id',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
