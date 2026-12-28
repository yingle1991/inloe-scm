-- 公开公示网站抓取内容：增加地区标识与 AI 行业分类字段
-- 地区按站点目录（inloe_notice_site.region）及链接目录回填；AI 分类由平台默认模型服务商识别
-- 已初始化过 20261237_notice_sites.sql 的环境执行本迁移即可

SET NAMES utf8mb4;

ALTER TABLE inloe_notice_article
  ADD COLUMN region VARCHAR(32) NOT NULL DEFAULT '' COMMENT '地区标识（根据站点目录/链接目录识别）' AFTER source,
  ADD COLUMN ai_category VARCHAR(255) NOT NULL DEFAULT '' COMMENT 'AI识别行业分类（逗号分隔，可多选）' AFTER region,
  ADD COLUMN ai_classified_at DATETIME(3) NULL COMMENT 'AI分类时间（NULL 表示尚未识别）' AFTER ai_category,
  ADD KEY idx_notice_article_region (region),
  ADD KEY idx_notice_article_classified (ai_classified_at);

UPDATE inloe_notice_article a
  JOIN inloe_notice_site s ON s.id = a.site_id
  SET a.region = s.region
  WHERE a.region = '' AND s.region <> '';
