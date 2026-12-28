-- 更新公开公示资讯 AI 分类映射：新增 发改/工信/科技，建筑 → AI建筑，其他 → 其它
-- 仅迁移存量文章中的旧标签值，不触发重新分类

SET NAMES utf8mb4;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',建筑,', ',AI建筑,'))
WHERE FIND_IN_SET('建筑', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',其他,', ',其它,'))
WHERE FIND_IN_SET('其他', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = '其它'
WHERE ai_category = '' OR ai_category IS NULL;
