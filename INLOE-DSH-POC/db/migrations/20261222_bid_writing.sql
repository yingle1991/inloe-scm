-- 标书撰写：事实确认 + 格式优先目录 + 章节版本 + 一致性检查问题
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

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
