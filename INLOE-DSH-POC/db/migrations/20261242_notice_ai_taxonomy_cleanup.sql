-- 清理公开公示资讯 AI 分类：移除已下线的分类标签，无有效标签时归入“其他”
-- 分类 key 变化（building → aibuilding、去掉 '-'）只影响推送请求，不改变中文标签值

SET NAMES utf8mb4;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',发展改革,', ','))
WHERE FIND_IN_SET('发展改革', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',工业和信息化,', ','))
WHERE FIND_IN_SET('工业和信息化', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',政策公开,', ','))
WHERE FIND_IN_SET('政策公开', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',核工业,', ','))
WHERE FIND_IN_SET('核工业', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',海洋工程,', ','))
WHERE FIND_IN_SET('海洋工程', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',生物医药,', ','))
WHERE FIND_IN_SET('生物医药', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',石油化工,', ','))
WHERE FIND_IN_SET('石油化工', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',社会服务,', ','))
WHERE FIND_IN_SET('社会服务', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',航空航天,', ','))
WHERE FIND_IN_SET('航空航天', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',通知公告,', ','))
WHERE FIND_IN_SET('通知公告', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = '其他'
WHERE ai_category = '';
