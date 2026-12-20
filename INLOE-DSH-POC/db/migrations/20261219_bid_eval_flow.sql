-- 标书评标流程编排：五阶段（extract/tender/bid_parse/scoring/report）× 九个 BBMG 数字员工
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
