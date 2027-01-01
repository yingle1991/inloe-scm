-- 入库预定品类（看板#67）：选定后整批归该品类，覆盖自动识别碎片。只灌 inloe-test。
ALTER TABLE kb_ingest ADD COLUMN preset_category VARCHAR(64) NULL COMMENT '预定品类，整批覆盖自动识别';
