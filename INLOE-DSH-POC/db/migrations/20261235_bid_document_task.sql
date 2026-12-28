-- 项目文件与 AI 分析任务关联（同一文件可多次发起分析，展示最新一次结果）
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS bid_document_task (
  tenant_id   CHAR(26)     NOT NULL,
  project_id  CHAR(26)     NOT NULL,
  document_id CHAR(26)     NOT NULL,
  task_id     CHAR(26)     NOT NULL,
  created_by  VARCHAR(26)  NULL COMMENT '创建任务时的上传人/发起人',
  created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (document_id, task_id),
  KEY idx_bdt_task (task_id),
  KEY idx_bdt_doc_time (tenant_id, project_id, document_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='项目文件与 AI 分析任务关联';
