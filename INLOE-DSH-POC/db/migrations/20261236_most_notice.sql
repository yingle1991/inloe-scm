-- 科技部通知公告数字员工（sol-gov-notice-assistant）数据表（MySQL 8.0，可重复执行）
-- 数据来源：国家科技管理信息系统公共服务平台 https://service.most.gov.cn/kjjh_tztg/

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_most_notice (
  id               BIGINT        NOT NULL AUTO_INCREMENT,
  url              VARCHAR(512)  NOT NULL COMMENT '详情页链接（唯一）',
  title            VARCHAR(512)  NOT NULL COMMENT '标题',
  publish_date     DATE          NULL COMMENT '发布日期（规范为 YYYY-MM-DD）',
  source           VARCHAR(255)  NOT NULL DEFAULT '' COMMENT '来源单位',
  content          MEDIUMTEXT    NULL COMMENT '正文纯文本（外链为空）',
  content_length   INT           NOT NULL DEFAULT 0 COMMENT '正文字符数',
  external         TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否外链（仅记录列表元信息）',
  first_crawled_at DATETIME(3)   NOT NULL COMMENT '首次抓取时间',
  last_crawled_at  DATETIME(3)   NOT NULL COMMENT '最近抓取时间',
  created_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_most_notice_url (url),
  KEY idx_most_notice_publish (publish_date, id),
  KEY idx_most_notice_source (source)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='科技部通知公告（定时爬虫写入）';

CREATE TABLE IF NOT EXISTS inloe_most_notice_schedule (
  id              TINYINT      NOT NULL DEFAULT 1 COMMENT '单行配置固定为 1',
  enabled         TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否启用定时爬取',
  cron_expression VARCHAR(64)  NOT NULL DEFAULT '0 0 8 * * *' COMMENT 'Spring 6 位 Cron（秒 分 时 日 月 周）',
  next_run_at     DATETIME(3)  NULL COMMENT '下次触发时间',
  updated_by      VARCHAR(64)  NULL COMMENT '最近修改人',
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='科技部通知公告定时爬取配置';

INSERT INTO inloe_most_notice_schedule (id, enabled, cron_expression, updated_by)
VALUES (1, 1, '0 0 8 * * *', 'system')
ON DUPLICATE KEY UPDATE id = id;

CREATE TABLE IF NOT EXISTS inloe_most_notice_run (
  id            BIGINT        NOT NULL AUTO_INCREMENT,
  trigger_type  VARCHAR(16)   NOT NULL COMMENT '触发方式：MANUAL/SCHEDULE',
  mode          VARCHAR(16)   NOT NULL COMMENT '抓取模式：INCREMENTAL/FULL',
  status        VARCHAR(16)   NOT NULL COMMENT '状态：RUNNING/SUCCEEDED/FAILED',
  pages_total   INT           NOT NULL DEFAULT 0 COMMENT '抓取的列表页数',
  list_total    INT           NOT NULL DEFAULT 0 COMMENT '列表条目数',
  inserted_count INT          NOT NULL DEFAULT 0 COMMENT '新增条数',
  updated_count  INT          NOT NULL DEFAULT 0 COMMENT '更新/已存在条数',
  detail_failed  INT          NOT NULL DEFAULT 0 COMMENT '详情抓取失败数',
  external_count INT          NOT NULL DEFAULT 0 COMMENT '外链条数（仅元信息）',
  error_message VARCHAR(1000) NULL COMMENT '失败原因',
  operator      VARCHAR(64)   NULL COMMENT '触发人（手工为用户 ID，定时为 scheduler）',
  started_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  finished_at   DATETIME(3)   NULL,
  PRIMARY KEY (id),
  KEY idx_most_notice_run_started (started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='科技部通知公告爬取执行记录';
