-- 公开公示资讯推送记录：按“文章 + AI分类标签”记录推送结果、内容指纹与失败原因
-- 供推送端点（PUT /api/admin/documents/bulk）增量推送与失败重试使用

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_notice_article_push (
  id              BIGINT        NOT NULL AUTO_INCREMENT,
  article_id      BIGINT        NOT NULL COMMENT 'inloe_notice_article.id',
  label_key       VARCHAR(64)   NOT NULL COMMENT 'AI分类映射文件 key',
  label_value     VARCHAR(64)   NOT NULL DEFAULT '' COMMENT 'AI分类中文标签值',
  content_hash    CHAR(64)      NOT NULL COMMENT '推送内容指纹（不含 timestamp）',
  status          VARCHAR(16)   NOT NULL DEFAULT 'FAILED' COMMENT '最近一次推送结果：SUCCEEDED/FAILED',
  last_error      VARCHAR(500)  NOT NULL DEFAULT '' COMMENT '最近一次失败原因',
  pushed_at       DATETIME(3)   NULL COMMENT '最近一次成功推送时间',
  last_attempt_at DATETIME(3)   NULL COMMENT '最近一次尝试时间',
  created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_notice_push_article_label (article_id, label_key),
  KEY idx_notice_push_status (status),
  KEY idx_notice_push_pushed_at (pushed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='公开公示资讯推送记录';
