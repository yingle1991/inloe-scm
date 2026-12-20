-- 视频知识直接写入千帆知识库：记录 INLOE 切片与千帆 CreateChunk 返回的切片 ID 映射，
-- 用于同资产重复同步时先 DeleteChunk 清理旧切片，避免产生重复知识。
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS video_kb_chunk_map (
  map_id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  tenant_id          VARCHAR(26)  NOT NULL,
  asset_id           VARCHAR(32)  NOT NULL,
  sync_id            VARCHAR(32)  NOT NULL COMMENT '产生该映射的同步记录',
  source_chunk_id    VARCHAR(32)  NOT NULL COMMENT 'INLOE 视频知识切片 ID',
  target_kb_id       VARCHAR(128) NOT NULL COMMENT '目标千帆知识库 ID',
  target_document_id VARCHAR(128) NOT NULL COMMENT '千帆承载文档 ID',
  qianfan_chunk_id   VARCHAR(128) NOT NULL COMMENT '千帆切片 ID（用于重同步时清理旧切片）',
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (map_id),
  KEY idx_video_kb_map_asset (tenant_id, asset_id, target_kb_id, target_document_id),
  KEY idx_video_kb_map_sync (sync_id),
  KEY idx_video_kb_map_qianfan (tenant_id, asset_id, qianfan_chunk_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='视频切片到千帆知识库切片的映射（支持重同步幂等清理）';
