-- 移除公开公示资讯 AI 分类中的旧“六张网”总类；细分为水网/新型电网/算力网/新一代通信网/城市地下管网/物流网
-- 存量文章移除旧标签后由 AI 重新分类补齐新分类，无有效标签时归入“其它”

SET NAMES utf8mb4;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',六张网,', ','))
WHERE FIND_IN_SET('六张网', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = '其它'
WHERE ai_category = '' OR ai_category IS NULL;
