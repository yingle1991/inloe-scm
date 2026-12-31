-- 公开公示资讯地区值统一：国家级站点的“全国”改为“国家”
-- 同步更新站点目录、存量文章地区；推送内容指纹包含地区，下一次增量推送会自动重推以更新下游 province 字段

SET NAMES utf8mb4;

UPDATE inloe_notice_site
SET region = '国家'
WHERE TRIM(region) = '全国';

UPDATE inloe_notice_article
SET region = '国家'
WHERE TRIM(region) = '全国';

UPDATE inloe_notice_article a
  JOIN inloe_notice_site s ON s.id = a.site_id
  SET a.region = '国家'
  WHERE a.region = '' AND s.region = '国家';
