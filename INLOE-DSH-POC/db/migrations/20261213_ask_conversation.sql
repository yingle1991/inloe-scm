-- M3 问数会话：Java 侧保存对话与消息，任务执行仍由网关 bid-ask 员工承担。
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS ask_conversation (
  conversation_id VARCHAR(26)  NOT NULL,
  tenant_id       CHAR(26)     NOT NULL,
  project_id      CHAR(26)     NOT NULL,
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
