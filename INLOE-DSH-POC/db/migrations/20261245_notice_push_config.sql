-- 公开公示资讯推送端点维护：管理端可修改推送 URL，令牌仍由环境变量 INLOE_NOTICE_PUSH_TOKEN 注入
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_notice_push_config (
  id           TINYINT      NOT NULL DEFAULT 1 COMMENT '单行配置，固定为 1',
  endpoint_url VARCHAR(512) NOT NULL COMMENT '外部文档推送端点 URL（PUT documents/bulk）',
  updated_by   VARCHAR(128) NOT NULL DEFAULT '' COMMENT '最近修改人',
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='公开公示资讯推送端点配置';
