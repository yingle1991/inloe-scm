-- 批次 A：招采项目补齐 zc 侧字段与阶段枚举
ALTER TABLE bid_project
  ADD COLUMN code  VARCHAR(64)   NULL COMMENT '招标编号' AFTER name,
  ADD COLUMN buyer VARCHAR(255)  NULL COMMENT '招标人/采购单位' AFTER code,
  ADD COLUMN note  VARCHAR(1000) NULL COMMENT '备注' AFTER stage,
  MODIFY COLUMN stage VARCHAR(24) NOT NULL DEFAULT 'tender'
    COMMENT 'tender 发标/evaluating 评标/awarded 定标/archived 归档';

UPDATE bid_project
SET stage = CASE stage
    WHEN 'tender' THEN 'tender'
    WHEN 'evaluating' THEN 'evaluating'
    WHEN 'awarded' THEN 'awarded'
    WHEN 'archived' THEN 'archived'
    WHEN '解读' THEN 'tender'
    WHEN '归档' THEN 'archived'
    ELSE 'evaluating'
  END;
