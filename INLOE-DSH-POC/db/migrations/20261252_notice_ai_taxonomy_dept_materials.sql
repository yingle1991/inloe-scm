-- 公开公示资讯 AI 分类名称调整：NDRC→发改部门、MIIT→工信部门、MOST→科技管理部门，并新增 BA→新材料
-- 同步迁移存量文章与推送记录中的旧中文标签；BA 由后续 AI 分类识别产生

SET NAMES utf8mb4;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',国家发展改革委,', ',发改部门,'))
WHERE FIND_IN_SET('国家发展改革委', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',发改,', ',发改部门,'))
WHERE FIND_IN_SET('发改', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',工业和信息化部,', ',工信部门,'))
WHERE FIND_IN_SET('工业和信息化部', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',工信,', ',工信部门,'))
WHERE FIND_IN_SET('工信', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',科技部,', ',科技管理部门,'))
WHERE FIND_IN_SET('科技部', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',科技,', ',科技管理部门,'))
WHERE FIND_IN_SET('科技', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',国家发展改革委,', ',发改部门,'))
WHERE FIND_IN_SET('国家发展改革委', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',发改,', ',发改部门,'))
WHERE FIND_IN_SET('发改', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',工业和信息化部,', ',工信部门,'))
WHERE FIND_IN_SET('工业和信息化部', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',工信,', ',工信部门,'))
WHERE FIND_IN_SET('工信', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',科技部,', ',科技管理部门,'))
WHERE FIND_IN_SET('科技部', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',科技,', ',科技管理部门,'))
WHERE FIND_IN_SET('科技', label_value) > 0;
