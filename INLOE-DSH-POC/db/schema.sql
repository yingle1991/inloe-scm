-- INLOE DSH POC 数据库初始化（MySQL 8.0）
-- 与《V2.0 技术架构与实施设计》第 7 章对齐：业务数据与运行数据分离，租户字段全表必带。
-- POC 范围：只建支撑端到端链路的最小表集，其余表在正式工程按第 7.2 节补齐。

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

CREATE TABLE IF NOT EXISTS bid_project (
  project_id   CHAR(26)     NOT NULL COMMENT '项目主键',
  tenant_id    CHAR(26)     NOT NULL COMMENT '所属租户',
  name         VARCHAR(255) NOT NULL COMMENT '项目名称',
  bidder_role  VARCHAR(16)  NOT NULL DEFAULT 'BIDDER' COMMENT 'BIDDER/TENDERER',
  deadline     DATETIME(3)  NULL COMMENT '投标截止时间',
  stage        VARCHAR(24)  NOT NULL DEFAULT 'INTEPRET' COMMENT '解读/资信/技术/报价/评审/归档',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  deleted_at   DATETIME(3)  NULL,
  PRIMARY KEY (project_id),
  KEY idx_project_tenant (tenant_id, stage)
) COMMENT '招投标项目';

CREATE TABLE IF NOT EXISTS bid_document (
  document_id  CHAR(26)     NOT NULL COMMENT '文件主键',
  tenant_id    CHAR(26)     NOT NULL,
  project_id   CHAR(26)     NOT NULL,
  filename     VARCHAR(255) NOT NULL,
  version      VARCHAR(32)  NOT NULL DEFAULT 'V1.0',
  page_count   INT          NOT NULL DEFAULT 0,
  content_hash CHAR(64)     NOT NULL COMMENT '内容指纹，用于证据校验',
  status       VARCHAR(24)  NOT NULL DEFAULT 'PARSING' COMMENT 'PARSING/READY/FAILED',
  storage_key  VARCHAR(512) NOT NULL COMMENT '对象存储键',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (document_id),
  KEY idx_document_project (tenant_id, project_id, version)
) COMMENT '项目文件';

CREATE TABLE IF NOT EXISTS bid_task (
  task_id           CHAR(26)    NOT NULL COMMENT '任务主键',
  tenant_id         CHAR(26)    NOT NULL,
  project_id        CHAR(26)    NOT NULL,
  agent_id          VARCHAR(64) NOT NULL COMMENT '数字员工标识，如 bid-analysis',
  task_type         VARCHAR(48) NOT NULL,
  client_request_id VARCHAR(64) NULL COMMENT '幂等键',
  state             VARCHAR(24) NOT NULL COMMENT '九态：CREATED/AUTHORIZED/QUEUED/RUNNING/WAITING_APPROVAL/COMPLETED/FAILED/CANCELLED/TIMEOUT',
  state_changed_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  session_ref       VARCHAR(64) NULL COMMENT 'DSH 会话引用，不存会话内容',
  input_digest      CHAR(64)    NULL COMMENT '输入参数摘要，用于复现',
  approval_required TINYINT(1)  NOT NULL DEFAULT 0,
  deadline_at       DATETIME(3) NULL COMMENT '任务级超时基准',
  error_code        VARCHAR(48) NULL,
  result_ref        VARCHAR(128) NULL COMMENT '结果对象存储键',
  result_json       JSON        NULL COMMENT 'POC 直存结果原文；生产应由 result_ref 指向对象存储',
  created_at        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (task_id),
  UNIQUE KEY uk_task_request (client_request_id),
  KEY idx_task_board (tenant_id, project_id, state, state_changed_at)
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
  KEY idx_audit_tenant_time (tenant_id, at)
) COMMENT '审计日志（七项基线：谁/何时/对什么/做什么/依据/结果/为什么）';

-- ---------------------------------------------------------------------------
-- 示例数据（POC 演示用，正式环境禁止写入）
-- ---------------------------------------------------------------------------
INSERT IGNORE INTO sys_tenant (tenant_id, name) VALUES ('tenant_001', '演示企业（POC）');
INSERT IGNORE INTO bid_project (project_id, tenant_id, name, deadline, stage)
VALUES ('project_001', 'tenant_001', '滨江新区污水处理厂提标改造工程施工总承包', '2026-12-11 09:30:00.000', '资信');