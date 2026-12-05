-- W2-A1 网关运行态表
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
-- 运行态表由网关写入；Java 的 bid_* 表继续作为业务投影，两者以 task_id 关联。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS gw_task (
  task_id           VARCHAR(32)  NOT NULL COMMENT '任务主键',
  tenant_id         VARCHAR(32)  NOT NULL COMMENT '租户',
  project_id        VARCHAR(32)  NOT NULL COMMENT '项目',
  task_type         VARCHAR(48)  NOT NULL COMMENT '任务类型',
  agent_profile     VARCHAR(64)  NOT NULL COMMENT '数字员工标识',
  client_request_id VARCHAR(64)  NULL COMMENT '幂等键；同一租户内唯一',
  state             VARCHAR(24)  NOT NULL COMMENT '九态',
  state_changed_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  approval_required TINYINT(1)   NOT NULL DEFAULT 0,
  tool_allowlist    JSON         NULL COMMENT '工具白名单',
  knowledge_scope   VARCHAR(32)  NOT NULL DEFAULT 'project',
  deadline_at       DATETIME(3)  NULL COMMENT '任务级截止时间',
  timeout_at        DATETIME(3)  NULL COMMENT '实际超时时间',
  tool_call_count   INT          NOT NULL DEFAULT 0,
  input             JSON         NOT NULL COMMENT '任务输入',
  result            JSON         NULL COMMENT '结构化结果',
  error_code        VARCHAR(48)  NULL,
  session_ref       VARCHAR(64)  NULL COMMENT 'DSH 会话引用',
  version           BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (task_id),
  UNIQUE KEY uk_gw_task_request (tenant_id, client_request_id),
  KEY idx_gw_task_state (state, updated_at),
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
  KEY idx_gw_approval_task (task_id, status, requested_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='网关运行态审批';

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
