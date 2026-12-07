-- 租户 → 招采数仓企业凭证：每个租户使用本企业的只读令牌，令牌加密存储。
-- 未配置行的租户回退到全局 INLOE_DATA_MCP_TOKEN（POC 默认租户）。
CREATE TABLE IF NOT EXISTS inloe_data_credential (
  tenant_id      VARCHAR(26)  NOT NULL,
  company_name   VARCHAR(128) NOT NULL COMMENT '数仓采购单位全称，须与 company_name 完全一致',
  company_code   VARCHAR(64)  NULL COMMENT '企业编码，仅用于展示与核对',
  token_cipher   VARCHAR(1024) NULL COMMENT 'v1.<iv>.<cipher>，AES-256-GCM',
  base_url       VARCHAR(255) NULL COMMENT '该租户的数仓 MCP 地址，空则用全局 INLOE_DATA_MCP_URL',
  enabled        TINYINT(1)   NOT NULL DEFAULT 1,
  created_by     VARCHAR(64)  NOT NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_by     VARCHAR(64)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='租户企业数据凭证（令牌加密存储）';
