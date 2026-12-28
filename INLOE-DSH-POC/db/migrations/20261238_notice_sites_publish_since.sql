-- 公开公示网站：增加抓取发布时间下限参数（NULL 默认最近一次 10 月 1 日）
-- 已初始化过 20261237_notice_sites.sql 的环境执行本迁移即可

SET NAMES utf8mb4;

ALTER TABLE inloe_notice_site
  ADD COLUMN publish_since DATE NULL COMMENT '仅保留该日期及以后发布的公告；NULL 默认最近一次10月1日'
  AFTER max_items;
