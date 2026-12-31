-- 清理公开公示资讯推送记录中残留的旧 AI 分类标签，保持与官方主题码值一致
-- 其他 → 其它、建筑 → AI建筑；“六张网”总类已下线并细分为六类，旧指纹记录不再参与去重，清理后按新分类重新推送

SET NAMES utf8mb4;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',其他,', ',其它,'))
WHERE FIND_IN_SET('其他', label_value) > 0;

UPDATE inloe_notice_article_push
SET label_value = TRIM(BOTH ',' FROM REPLACE(CONCAT(',', label_value, ','), ',建筑,', ',AI建筑,'))
WHERE FIND_IN_SET('建筑', label_value) > 0;

DELETE FROM inloe_notice_article_push
WHERE FIND_IN_SET('sixnetworks', label_key) > 0;
