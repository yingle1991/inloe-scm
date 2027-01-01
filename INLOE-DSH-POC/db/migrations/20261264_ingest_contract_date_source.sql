-- 合同日期自动识别来源（签订/生效日期抽取，手动可覆盖）。只灌 inloe-test。
ALTER TABLE kb_ingest ADD COLUMN contract_date_source VARCHAR(255) NULL COMMENT '合同日期来源：自动识别片段或手动填写';
