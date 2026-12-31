-- 用户上下文记忆（按租户 + 账号隔离）：供 DSH Inloe 插件记忆面板与自动汇总读写
-- 纯文本条目，不落任何凭据；entries_json 为 [{id,text,source,created_at,updated_at}]

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_user_memory (
  tenant_id VARCHAR(26) NOT NULL,
  user_id VARCHAR(64) NOT NULL,
  username VARCHAR(64) NOT NULL DEFAULT '',
  enabled TINYINT(1) NOT NULL DEFAULT 1,
  entries_json JSON NOT NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (tenant_id, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
