-- 公开公示资讯 AI 分类映射切换为官方主题码值：
-- NDRC/MIIT/MOST + AA~AZ + ZZ 作为映射 key，主题名称为中文标签 value
-- 同步迁移存量文章标签与推送记录，保留既有推送去重关系

SET NAMES utf8mb4;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',发改,', ',国家发展改革委,'))
WHERE FIND_IN_SET('发改', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',工信,', ',工业和信息化部,'))
WHERE FIND_IN_SET('工信', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', REPLACE(ai_category, '，', ','), ','), ',科技,', ',科技部,'))
WHERE FIND_IN_SET('科技', REPLACE(ai_category, '，', ',')) > 0;

UPDATE inloe_notice_article
SET ai_category = '其它'
WHERE ai_category = '' OR ai_category IS NULL;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',发改,', ',国家发展改革委,'))
WHERE FIND_IN_SET('发改', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',工信,', ',工业和信息化部,'))
WHERE FIND_IN_SET('工信', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',科技,', ',科技部,'))
WHERE FIND_IN_SET('科技', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',fagai,', ',NDRC,'))
WHERE FIND_IN_SET('fagai', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',gongxin,', ',MIIT,'))
WHERE FIND_IN_SET('gongxin', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',keji,', ',MOST,'))
WHERE FIND_IN_SET('keji', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',ai,', ',AA,'))
WHERE FIND_IN_SET('ai', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',DigitalIntelligence,', ',AH,'))
WHERE FIND_IN_SET('DigitalIntelligence', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',sixnetworksA,', ',AB,'))
WHERE FIND_IN_SET('sixnetworksA', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',sixnetworksB,', ',AC,'))
WHERE FIND_IN_SET('sixnetworksB', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',sixnetworksC,', ',AD,'))
WHERE FIND_IN_SET('sixnetworksC', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',sixnetworksD,', ',AE,'))
WHERE FIND_IN_SET('sixnetworksD', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',sixnetworksE,', ',AF,'))
WHERE FIND_IN_SET('sixnetworksE', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',sixnetworksF,', ',AG,'))
WHERE FIND_IN_SET('sixnetworksF', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',carbon,', ',AI,'))
WHERE FIND_IN_SET('carbon', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',waste,', ',AJ,'))
WHERE FIND_IN_SET('waste', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',underground,', ',AK,'))
WHERE FIND_IN_SET('underground', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',urban,', ',AL,'))
WHERE FIND_IN_SET('urban', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',basicscience,', ',AM,'))
WHERE FIND_IN_SET('basicscience', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',housing,', ',AN,'))
WHERE FIND_IN_SET('housing', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',engineering,', ',AO,'))
WHERE FIND_IN_SET('engineering', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',aibuilding,', ',AP,'))
WHERE FIND_IN_SET('aibuilding', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',circular,', ',AQ,'))
WHERE FIND_IN_SET('circular', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',data,', ',AR,'))
WHERE FIND_IN_SET('data', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',energy,', ',AS,'))
WHERE FIND_IN_SET('energy', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',eco,', ',AT,'))
WHERE FIND_IN_SET('eco', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',techadmin,', ',AU,'))
WHERE FIND_IN_SET('techadmin', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',techproject,', ',AV,'))
WHERE FIND_IN_SET('techproject', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',instrument,', ',AW,'))
WHERE FIND_IN_SET('instrument', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',bci,', ',AX,'))
WHERE FIND_IN_SET('bci', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',xiongan,', ',AY,'))
WHERE FIND_IN_SET('xiongan', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',disruptive,', ',AZ,'))
WHERE FIND_IN_SET('disruptive', label_key) > 0;

UPDATE inloe_notice_article_push
SET label_key = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_key, ','), ',other,', ',ZZ,'))
WHERE FIND_IN_SET('other', label_key) > 0;
