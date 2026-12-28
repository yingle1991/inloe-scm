-- API 令牌登录会话（Java 统一认证源）：仅保存令牌 SHA-256 摘要，明文令牌只在登录响应返回一次。
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS sys_auth_session (
  session_id   CHAR(26)     NOT NULL COMMENT '会话主键',
  token_hash   CHAR(64)     NOT NULL COMMENT '令牌 SHA-256 摘要（不存明文）',
  user_id      CHAR(26)     NOT NULL COMMENT '所属用户 sys_user.user_id',
  tenant_id    CHAR(26)     NOT NULL COMMENT '所属租户',
  username     VARCHAR(64)  NOT NULL COMMENT '登录名快照',
  role         VARCHAR(24)  NOT NULL COMMENT '角色快照',
  app          VARCHAR(32)  NOT NULL DEFAULT 'inloe' COMMENT '登录应用标识',
  expires_at   DATETIME(3)  NOT NULL COMMENT '令牌过期时间',
  revoked_at   DATETIME(3)  NULL COMMENT '吊销时间；空表示有效',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  last_used_at DATETIME(3)  NULL,
  PRIMARY KEY (session_id),
  UNIQUE KEY uk_auth_session_token_hash (token_hash),
  KEY idx_auth_session_user (tenant_id, user_id),
  KEY idx_auth_session_expires (expires_at)
) COMMENT 'API 令牌登录会话（仅存令牌 SHA-256 摘要）';
