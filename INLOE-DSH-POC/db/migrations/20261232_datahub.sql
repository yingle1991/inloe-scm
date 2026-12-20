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
