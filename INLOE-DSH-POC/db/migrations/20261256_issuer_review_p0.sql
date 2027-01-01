-- 招标侧采购文件发布前审查 P0：规则库/审查任务/逐轮结果/字段抽取/确认流水/导出记录 + bid_finding 扩列
-- 依据：issuer-review-dev-plan.md §4（窄口径+预埋：只招标侧落扩列模型，投标侧旧路径不动）
-- 适用：MySQL 8.0；可重复执行（建表 IF NOT EXISTS，扩列走 information_schema 判重）。
-- 约定：全部带 tenant_id、不建外键，与既有 bid_* 表一致；招标侧 finding 只追加不删除。

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1) 规则库：issuer_rule（草稿，可编辑）+ issuer_rule_checkpoint（判定点 1:N）
--    阈值属性（法规红线/经验预警）落判定点级，复合规则可红线与经验并存。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS issuer_rule (
  rule_id            VARCHAR(32)   NOT NULL COMMENT '沿用负面清单编号，如 1.6.1；去重后保留映射见 dedupe_from',
  tenant_id          CHAR(26)      NOT NULL,
  name               VARCHAR(255)  NOT NULL COMMENT '规则名称',
  part               VARCHAR(64)   NULL COMMENT '所属部分（合规性/完整性/逻辑一致性/风险性）',
  dimension          VARCHAR(64)   NULL COMMENT '所属维度（资格要求/时限/保证金等）',
  risk_level         VARCHAR(16)   NOT NULL COMMENT '清单原风险等级 fatal/serious/general/advice（致命/严重/一般/建议）',
  judge_type         VARCHAR(8)    NOT NULL COMMENT '判定类型 A硬规则/B语义/C外部数据',
  applicable_methods JSON          NULL COMMENT '适用采购方式[]，空=全部',
  applicable_categories JSON       NULL COMMENT '适用品类[]（工程/货物/服务），空=全部',
  legal_basis        JSON          NULL COMMENT '法规依据[]（名称+条号+版本时点）',
  enterprise_basis   JSON          NULL COMMENT '企业制度依据（挂载层，可空；对外只出现泛称）',
  violation_example  VARCHAR(2000) NULL COMMENT '违规示例',
  suggestion_template VARCHAR(2000) NULL COMMENT '整改建议模板',
  sample_json        JSON          NULL COMMENT '正/负回归样本（P0 先 JSON 字段，量大再拆表）',
  source             VARCHAR(32)   NULL COMMENT '来源：法规/地方清单/企业制度/经验',
  dedupe_from        VARCHAR(255)  NULL COMMENT '去重映射：合并掉的旧编号，逗号分隔',
  depends_on         VARCHAR(255)  NULL COMMENT '依赖/关联规则编号（防双报合并展示）',
  enabled            TINYINT(1)    NOT NULL DEFAULT 1 COMMENT '启停状态',
  toggle_reason      VARCHAR(1000) NULL COMMENT '最近一次启停理由（必填，服务层校验）',
  created_by         VARCHAR(64)   NULL,
  updated_by         VARCHAR(64)   NULL,
  created_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, rule_id),
  KEY idx_issuer_rule_filter (tenant_id, judge_type, risk_level, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='招标侧审查规则草稿（可编辑，发布冻结到 issuer_rule_release）';

CREATE TABLE IF NOT EXISTS issuer_rule_checkpoint (
  checkpoint_id   VARCHAR(64)   NOT NULL COMMENT '判定点编号，如 1.6.1#1',
  tenant_id       CHAR(26)      NOT NULL,
  rule_id         VARCHAR(32)   NOT NULL,
  executor_type   VARCHAR(32)   NOT NULL COMMENT 'keyword/numeric/date_interval/completeness/score_arith/cross_field/semantic/external',
  threshold_kind  VARCHAR(16)   NOT NULL COMMENT '法规红线 legal / 经验预警 experience',
  params_json     JSON          NULL COMMENT '判定参数（阈值/词表/矩阵等，按 executor_type 做 Schema 校验）',
  prompt_template MEDIUMTEXT    NULL COMMENT 'B 类语义提示词模板（带版本纪律，变更升规则版本）',
  prompt_version  VARCHAR(32)   NULL,
  required_data   VARCHAR(255)  NULL COMMENT 'C 类所需外部数据声明',
  enabled         TINYINT(1)    NOT NULL DEFAULT 1,
  sort_no         INT           NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, checkpoint_id),
  KEY idx_issuer_checkpoint_rule (tenant_id, rule_id, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='规则判定点（阈值属性在此级）';

-- ---------------------------------------------------------------------------
-- 2) 规则库版本：不可变快照，报告锁定引用（模式平移 bid_annotation_version）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS issuer_rule_release (
  release_id       CHAR(26)      NOT NULL,
  tenant_id        CHAR(26)      NOT NULL,
  version_no       VARCHAR(32)   NOT NULL COMMENT '语义化版本号，如 v1.0',
  snapshot_json    LONGTEXT      NOT NULL COMMENT '规则+判定点+阈值+启停全量快照（不可变）',
  change_note      VARCHAR(2000) NULL COMMENT '变更说明',
  regression_json  JSON          NULL COMMENT '发布前样本回归结果（不过不许发布）',
  submitted_by     VARCHAR(64)   NULL COMMENT '提交人',
  reviewed_by      VARCHAR(64)   NULL COMMENT '复核人（双人复核预埋）',
  published_at     DATETIME(3)   NULL,
  effective_from   DATETIME(3)   NULL COMMENT '生效日期',
  effective_to     DATETIME(3)   NULL COMMENT '失效日期（被新版取代时回填，不改快照）',
  created_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (release_id),
  UNIQUE KEY uk_issuer_release_version (tenant_id, version_no),
  KEY idx_issuer_release_effective (tenant_id, effective_from, effective_to)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='招标侧规则库版本（不可变快照，旧报告引用旧版本）';

-- ---------------------------------------------------------------------------
-- 3) 审查任务与每轮审查
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS issuer_review (
  review_id         CHAR(26)      NOT NULL,
  tenant_id         CHAR(26)      NOT NULL,
  org_id            CHAR(26)      NULL COMMENT '所属组织（组织子树可见范围）',
  project_id        CHAR(26)      NULL COMMENT '关联项目（可空，独立审查时为空）',
  title             VARCHAR(255)  NOT NULL COMMENT '审查任务标题/项目名称',
  purchase_method   VARCHAR(32)   NULL COMMENT '采购方式：招标/竞价/询比价/竞争性谈判(磋商)/单一来源/直接采购',
  category          VARCHAR(16)   NULL COMMENT '品类：工程/货物/服务',
  budget_amount     DECIMAL(18,2) NULL COMMENT '预算/最高限价（元，经办填报为一等事实）',
  metadata_json     JSON          NULL COMMENT '元数据：拟发布/截止等关键日期等',
  owner_user_id     VARCHAR(64)   NOT NULL COMMENT '经办人',
  status            VARCHAR(24)   NOT NULL DEFAULT 'draft'
                    COMMENT 'draft/parsing/pending/running/confirming/rectifying/rechecking/done/archived/void',
  current_document_id CHAR(26)    NULL COMMENT '当前文件版本（bid_document）',
  current_version_no INT          NOT NULL DEFAULT 0 COMMENT '当前文件版本号',
  locked_release_id CHAR(26)      NULL COMMENT '锁定规则库版本',
  overall_conclusion VARCHAR(32)  NULL COMMENT '总体结论：建议发布/整改后发布/不建议发布（提示性）',
  void_reason       VARCHAR(1000) NULL COMMENT '作废原因（必填，服务层校验；轨迹保留不删除）',
  created_at        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (review_id),
  KEY idx_issuer_review_owner (tenant_id, owner_user_id, status),
  KEY idx_issuer_review_status (tenant_id, status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='招标侧审查任务（一份文件一次审查全过程）';

CREATE TABLE IF NOT EXISTS issuer_review_run (
  run_id          CHAR(26)      NOT NULL,
  tenant_id       CHAR(26)      NOT NULL,
  review_id       CHAR(26)      NOT NULL,
  round_no        INT           NOT NULL COMMENT '轮次：1=初审，N=复审',
  document_id     CHAR(26)      NOT NULL COMMENT '本轮审查的文件版本',
  content_hash    CHAR(64)      NULL COMMENT '文件内容哈希（会签一致性校验）',
  rule_release_id CHAR(26)      NOT NULL COMMENT '本轮锁定规则库版本',
  status          VARCHAR(24)   NOT NULL DEFAULT 'queued'
                  COMMENT 'queued/parsing/judging/confirming/done/failed',
  coverage_json   JSON          NULL COMMENT '覆盖范围快照（启用/停用/分型构成/未判定原因汇总）',
  model_stats_json JSON         NULL COMMENT '模型调用统计（次数/耗时，B 类 P1）',
  error_message   VARCHAR(2000) NULL,
  started_at      DATETIME(3)   NULL,
  finished_at     DATETIME(3)   NULL,
  created_by      VARCHAR(64)   NULL,
  created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (run_id),
  UNIQUE KEY uk_issuer_run_round (review_id, round_no),
  KEY idx_issuer_run_review (tenant_id, review_id, round_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='每轮审查（初审/复审；同文件版本+同规则版本重复发起须幂等提示）';

-- ---------------------------------------------------------------------------
-- 4) 逐条规则逐轮结果：未命中也记「已查无命中」，不污染 finding 命中统计
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS issuer_rule_result (
  result_id     CHAR(26)      NOT NULL,
  tenant_id     CHAR(26)      NOT NULL,
  run_id        CHAR(26)      NOT NULL,
  rule_id       VARCHAR(32)   NOT NULL,
  checkpoint_id VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '判定点级结果时填；规则级汇总为空串（保证唯一键生效）',
  outcome       VARCHAR(16)   NOT NULL COMMENT 'hit/pass/na/unjudged/skipped',
  reason        VARCHAR(1000) NULL COMMENT '未判定/不适用/停用跳过原因（字段缺失/数据不足/模型不可用等）',
  finding_count INT           NOT NULL DEFAULT 0 COMMENT '本条命中 finding 数',
  created_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (result_id),
  UNIQUE KEY uk_issuer_rule_result (run_id, rule_id, checkpoint_id),
  KEY idx_issuer_rule_result_run (tenant_id, run_id, outcome)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='逐条规则逐轮结果（审查轨迹完整性+覆盖声明数据源）';

-- ---------------------------------------------------------------------------
-- 5) 字段抽取快照 DocumentFacts（run 级；经办修正留痕，不回写原文）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS issuer_document_fact (
  fact_id        CHAR(26)      NOT NULL,
  tenant_id      CHAR(26)      NOT NULL,
  run_id         CHAR(26)      NOT NULL,
  field_name     VARCHAR(64)   NOT NULL COMMENT '字段名：guarantee_amount/guarantee_ratio/publish_date/bid_deadline/score_total 等',
  value_text     VARCHAR(512)  NULL COMMENT '事实值（文本形态，数值/日期由 value_num/value_date 承载）',
  value_num      DECIMAL(18,4) NULL,
  value_date     DATETIME(3)   NULL,
  unit           VARCHAR(32)   NULL COMMENT '单位：CNY/ratio/days/score 等',
  confidence     DECIMAL(4,3)  NULL COMMENT '置信度 0..1（表格>正文正则>模型抽取）',
  source_kind    VARCHAR(16)   NOT NULL COMMENT 'metadata/rule/model/manual（元数据/规则路/模型路/人工修正）',
  block_seq      INT           NULL COMMENT '证据块序号（bid_block）',
  locator        VARCHAR(512)  NULL COMMENT '条款定位串（章节/页码）',
  evidence_quote VARCHAR(2000) NULL COMMENT '原文片段（可回指）',
  corrected_by   VARCHAR(64)   NULL COMMENT '人工修正人',
  corrected_at   DATETIME(3)   NULL,
  original_value VARCHAR(512)  NULL COMMENT '修正前原值',
  created_at     DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (fact_id),
  UNIQUE KEY uk_issuer_fact_field (run_id, field_name),
  KEY idx_issuer_fact_run (tenant_id, run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='字段抽取快照（抽不到不猜，依赖规则记未判定）';

-- ---------------------------------------------------------------------------
-- 6) finding 状态变更流水（只追加）+ 导出记录
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS issuer_finding_event (
  event_id     CHAR(26)      NOT NULL,
  tenant_id    CHAR(26)      NOT NULL,
  finding_id   CHAR(26)      NOT NULL COMMENT 'bid_finding.finding_id',
  review_id    CHAR(26)      NULL,
  action       VARCHAR(32)   NOT NULL
               COMMENT 'confirm_accept/confirm_reject/confirm_keep/rectify/recheck/note（采纳/驳回/说明保留/整改标记/复审判定/追加说明）',
  from_status  VARCHAR(64)   NULL,
  to_status    VARCHAR(64)   NULL,
  reason       VARCHAR(2000) NULL COMMENT '理由（驳回/说明保留必填，服务层校验）',
  operator_id  VARCHAR(64)   NOT NULL,
  created_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (event_id),
  KEY idx_issuer_finding_event (tenant_id, finding_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='finding 确认/整改/复审流水（只追加不修改，终态纠错走追加说明）';

CREATE TABLE IF NOT EXISTS issuer_report_export (
  export_id    CHAR(26)      NOT NULL,
  tenant_id    CHAR(26)      NOT NULL,
  review_id    CHAR(26)      NOT NULL,
  run_id       CHAR(26)      NULL,
  format       VARCHAR(16)   NOT NULL COMMENT 'html/csv/pdf',
  purpose      VARCHAR(255)  NULL COMMENT '用途：归档/会签材料等',
  file_hash    CHAR(64)      NULL COMMENT '导出文件哈希',
  exported_by  VARCHAR(64)   NOT NULL,
  created_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (export_id),
  KEY idx_issuer_export_review (tenant_id, review_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='报告导出记录（导出动作本身留痕，关键动作同步审计）';

-- ---------------------------------------------------------------------------
-- 7) bid_finding 扩列（招标侧统一结论；投标侧行为不变，新列投标侧为空）
--    check_code 命名空间：招标侧 ISSUER 前缀，与投标侧 A05/P01、围串标 D 类隔离。
--    status 同步映射粗粒度 open/closed 供旧查询兼容，细粒度以 confirm/rectify/recheck 组合表达。
-- ---------------------------------------------------------------------------
SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN review_id CHAR(26) NULL COMMENT ''招标侧审查任务（投标侧为空）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'review_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN run_id CHAR(26) NULL COMMENT ''招标侧审查轮次''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'run_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN rule_id VARCHAR(32) NULL COMMENT ''命中规则编号''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'rule_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN checkpoint_id VARCHAR(64) NULL COMMENT ''命中判定点''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'checkpoint_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN rule_release_id CHAR(26) NULL COMMENT ''锁定的规则库版本''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'rule_release_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN rule_name_snapshot VARCHAR(255) NULL COMMENT ''规则名快照（旧报告不 join 现行规则）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'rule_name_snapshot');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN basis_snapshot TEXT NULL COMMENT ''法规/制度依据快照''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'basis_snapshot');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN threshold_snapshot VARCHAR(1000) NULL COMMENT ''阈值参数快照''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'threshold_snapshot');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN risk_level VARCHAR(16) NULL COMMENT ''清单原四级 fatal/serious/general/advice''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'risk_level');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN disposition VARCHAR(16) NULL COMMENT ''处置档 blocker/must_fix/fix_advice/optimize（等级×确定性二维映射）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'disposition');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN judge_type VARCHAR(8) NULL COMMENT ''判定类型 A/B/C''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'judge_type');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN certainty VARCHAR(16) NULL COMMENT ''确定性 hard/suspect/warning''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'certainty');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN threshold_kind VARCHAR(16) NULL COMMENT ''法规红线 legal / 经验预警 experience''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'threshold_kind');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN locator VARCHAR(512) NULL COMMENT ''条款定位（章节/页码）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'locator');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN evidence_quote VARCHAR(2000) NULL COMMENT ''原文摘录（回验与展示）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'evidence_quote');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN measured_value VARCHAR(255) NULL COMMENT ''实测值（数值/日期类）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'measured_value');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN threshold_value VARCHAR(255) NULL COMMENT ''阈值（数值/日期类）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'threshold_value');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN fingerprint CHAR(64) NULL COMMENT ''跨轮配对指纹（规则+判定点+证据指纹哈希）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'fingerprint');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN prev_finding_id CHAR(26) NULL COMMENT ''复审配对的上轮 finding''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'prev_finding_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN confirm_action VARCHAR(16) NULL COMMENT ''确认闸门 accept/reject/keep（采纳/驳回/说明保留）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'confirm_action');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN confirm_by VARCHAR(64) NULL COMMENT ''确认人''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'confirm_by');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN confirm_at DATETIME(3) NULL COMMENT ''确认时间''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'confirm_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN confirm_reason VARCHAR(2000) NULL COMMENT ''确认理由（驳回/说明保留必填）''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'confirm_reason');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN rectify_status VARCHAR(16) NULL COMMENT ''整改状态 pending/partial/done/kept''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'rectify_status');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN rectify_by VARCHAR(64) NULL COMMENT ''整改人''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'rectify_by');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN rectify_at DATETIME(3) NULL COMMENT ''整改标记时间''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'rectify_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN rectify_document_id CHAR(26) NULL COMMENT ''整改对应文件版本''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'rectify_document_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD COLUMN recheck_result VARCHAR(24) NULL COMMENT ''复审结果 passed/still_hit/invalid/pending_manual''',
  'SELECT 1') FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND COLUMN_NAME = 'recheck_result');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD KEY idx_finding_issuer_review (tenant_id, review_id, disposition, status)',
  'SELECT 1') FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND INDEX_NAME = 'idx_finding_issuer_review');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD KEY idx_finding_issuer_run (run_id, rule_id)',
  'SELECT 1') FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND INDEX_NAME = 'idx_finding_issuer_run');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE bid_finding ADD KEY idx_finding_fingerprint (tenant_id, fingerprint)',
  'SELECT 1') FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bid_finding' AND INDEX_NAME = 'idx_finding_fingerprint');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
