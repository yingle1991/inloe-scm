-- #65 入库预览逐行排除（抵押物料等不入库），留痕可恢复，发布只入未排除行
ALTER TABLE kb_ingest_row ADD COLUMN excluded TINYINT NOT NULL DEFAULT 0;
ALTER TABLE kb_ingest_row ADD COLUMN excluded_by VARCHAR(64) NULL;
ALTER TABLE kb_ingest_row ADD COLUMN excluded_at DATETIME NULL;
ALTER TABLE kb_ingest_row ADD COLUMN exclude_reason VARCHAR(200) NULL;
