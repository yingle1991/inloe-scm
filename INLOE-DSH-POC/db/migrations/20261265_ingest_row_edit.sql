-- 看板#69 入库预览行可编辑纠错留痕（只灌 inloe-test，ensureEditColumns 兜底）
ALTER TABLE kb_ingest_row ADD COLUMN edited_by VARCHAR(64) NULL;
ALTER TABLE kb_ingest_row ADD COLUMN edited_at DATETIME NULL;
ALTER TABLE kb_ingest_row ADD COLUMN edit_log TEXT NULL;
