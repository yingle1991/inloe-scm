-- 视频解析与多模态知识管理（INLOE 独立模块）
-- 适用：MySQL 8.0；可对已有 inloe 库重复执行。
-- 口径：资产/转写/关键帧/解析结论/人工复核/混合切片/千帆同步包全部按 tenant_id 隔离，
--       org_id 继承上传人主组织用于组织级数据权限，视频与派生知识共用同一可见范围。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS video_asset (
  asset_id           VARCHAR(32)  NOT NULL COMMENT '视频资产主键',
  tenant_id          VARCHAR(26)  NOT NULL,
  project_id         VARCHAR(26)  NOT NULL DEFAULT 'project_001',
  org_id             VARCHAR(32)  NULL COMMENT '归属组织（权限继承键，空按根组织）',
  title              VARCHAR(255) NOT NULL COMMENT '标题',
  description        VARCHAR(1000) NULL,
  category           VARCHAR(32)  NOT NULL DEFAULT 'other'
                     COMMENT 'meeting 会议 / training 培训 / presentation 宣讲 / other 其他',
  tags_json          TEXT         NULL COMMENT '标签 JSON 数组',
  classification     VARCHAR(16)  NOT NULL DEFAULT 'internal'
                     COMMENT 'public 公开 / internal 内部 / restricted 机密（仅管理员/分析员/上传人可见）',
  filename           VARCHAR(255) NOT NULL,
  content_type       VARCHAR(128) NOT NULL,
  size_bytes         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  duration_seconds   INT          NULL COMMENT '时长（秒）',
  width              INT          NULL,
  height             INT          NULL,
  sha256             CHAR(64)     NULL,
  storage_key        VARCHAR(512) NOT NULL COMMENT '原始视频对象键',
  subtitle_key       VARCHAR(512) NULL COMMENT '可选旁路字幕对象键（SRT/VTT/TXT）',
  subtitle_filename  VARCHAR(255) NULL,
  status             VARCHAR(20)  NOT NULL DEFAULT 'UPLOADING'
                     COMMENT 'UPLOADING 待上传 / UPLOADED 已上传 / QUEUED 排队 / PROCESSING 解析中 / READY 就绪 / FAILED 失败',
  error_code         VARCHAR(64)  NULL,
  error_message      VARCHAR(500) NULL,
  language           VARCHAR(16)  NOT NULL DEFAULT 'zh',
  owner_id           VARCHAR(64)  NULL,
  owner_name         VARCHAR(128) NULL,
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (asset_id),
  KEY idx_video_asset_tenant (tenant_id, created_at),
  KEY idx_video_asset_org (tenant_id, org_id, status),
  KEY idx_video_asset_status (tenant_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='视频资产台账（上传/分类/标签/密级/状态/播放对象键）';

CREATE TABLE IF NOT EXISTS video_job (
  job_id          VARCHAR(32)  NOT NULL COMMENT '解析作业主键',
  asset_id        VARCHAR(32)  NOT NULL,
  tenant_id       VARCHAR(26)  NOT NULL,
  stage           VARCHAR(24)  NOT NULL DEFAULT 'INGEST'
                  COMMENT 'INGEST/TRANSCODE/TRANSCRIBE/VISION/ANALYZE/INDEX/DONE',
  status          VARCHAR(16)  NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/SUCCEEDED/FAILED',
  progress        TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0..100',
  message         VARCHAR(500) NULL,
  error_code      VARCHAR(64)  NULL,
  error_message   VARCHAR(500) NULL,
  started_at      DATETIME(3)  NULL,
  finished_at     DATETIME(3)  NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (job_id),
  KEY idx_video_job_asset (asset_id, created_at),
  KEY idx_video_job_status (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='视频解析作业（阶段/进度/错误，支持重启恢复）';

CREATE TABLE IF NOT EXISTS video_transcript_segment (
  segment_id      VARCHAR(32)  NOT NULL COMMENT '转写片段主键',
  asset_id        VARCHAR(32)  NOT NULL,
  tenant_id       VARCHAR(26)  NOT NULL,
  seq             INT          NOT NULL DEFAULT 0,
  start_ms        INT          NOT NULL DEFAULT 0,
  end_ms          INT          NOT NULL DEFAULT 0,
  speaker         VARCHAR(64)  NULL COMMENT '说话人',
  text            TEXT         NOT NULL,
  source          VARCHAR(16)  NOT NULL DEFAULT 'ASR' COMMENT 'ASR/SIDECAR/MOCK',
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (segment_id),
  KEY idx_video_seg_asset (asset_id, seq),
  KEY idx_video_seg_time (asset_id, start_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='带时间戳与说话人的转写片段';

CREATE TABLE IF NOT EXISTS video_keyframe (
  keyframe_id      VARCHAR(32)  NOT NULL COMMENT '关键帧主键',
  asset_id         VARCHAR(32)  NOT NULL,
  tenant_id        VARCHAR(26)  NOT NULL,
  seq              INT          NOT NULL DEFAULT 0,
  time_ms          INT          NOT NULL DEFAULT 0,
  image_key        VARCHAR(512) NULL COMMENT '关键帧图片对象键',
  ocr_text         TEXT         NULL COMMENT 'OCR/PPT 文本',
  caption          TEXT         NULL COMMENT 'VLM 画面理解',
  scene_label      VARCHAR(128) NULL COMMENT '画面标签（如 PPT 标题）',
  source           VARCHAR(24)  NOT NULL DEFAULT 'MOCK' COMMENT 'FFMPEG/OCR/VLM/MOCK',
  created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (keyframe_id),
  KEY idx_video_frame_asset (asset_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='关键帧（OCR/PPT 文本/画面理解）';

CREATE TABLE IF NOT EXISTS video_analysis (
  asset_id          VARCHAR(32)  NOT NULL COMMENT '每个资产保留一份当前解析结论',
  tenant_id         VARCHAR(26)  NOT NULL,
  kind              VARCHAR(16)  NOT NULL DEFAULT 'GENERAL' COMMENT 'MEETING/TRAINING/GENERAL',
  summary           TEXT         NULL,
  topics_json       MEDIUMTEXT   NULL COMMENT '[{title,summary,startMs}]',
  chapters_json     MEDIUMTEXT   NULL COMMENT '[{title,summary,startMs,endMs}]',
  knowledge_points_json MEDIUMTEXT NULL COMMENT '[{title,detail,startMs}]',
  actions_json      MEDIUMTEXT   NULL COMMENT '[{item,owner,dueDate,startMs}]',
  decisions_json    MEDIUMTEXT   NULL COMMENT '[{decision,startMs}]',
  key_clips_json    MEDIUMTEXT   NULL COMMENT '[{title,startMs,endMs,reason}]',
  quiz_json         MEDIUMTEXT   NULL COMMENT '[{question,options[],answer,explanation,startMs}]',
  generator         VARCHAR(32)  NOT NULL DEFAULT 'EXTRACTIVE' COMMENT 'EXTRACTIVE / LLM',
  model_provider_id VARCHAR(40)  NULL,
  model             VARCHAR(64)  NULL,
  prompt_version    VARCHAR(40)  NULL,
  status            VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT 待复核 / CONFIRMED 已确认',
  manual_revision   INT          NOT NULL DEFAULT 0 COMMENT '人工修订次数',
  reviewed_by       VARCHAR(64)  NULL,
  reviewed_by_name  VARCHAR(128) NULL,
  reviewed_at       DATETIME(3)  NULL,
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (asset_id),
  KEY idx_video_analysis_tenant (tenant_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='会议/培训智能解析结论（摘要/主题/决定/行动项/章节/知识点/金句片段/测验）';

CREATE TABLE IF NOT EXISTS video_review (
  review_id      VARCHAR(32)  NOT NULL COMMENT '复核记录主键',
  asset_id       VARCHAR(32)  NOT NULL,
  tenant_id      VARCHAR(26)  NOT NULL,
  action         VARCHAR(16)  NOT NULL COMMENT 'SAVE 人工修订 / CONFIRM 确认结论',
  comment        VARCHAR(500) NULL,
  actor_id       VARCHAR(64)  NULL,
  actor_name     VARCHAR(128) NULL,
  snapshot_json  MEDIUMTEXT   NULL COMMENT '动作后的结论快照',
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (review_id),
  KEY idx_video_review_asset (asset_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='解析结论人工复核记录（审计可追溯）';

CREATE TABLE IF NOT EXISTS video_knowledge_chunk (
  chunk_id          VARCHAR(32)  NOT NULL COMMENT '知识切片主键',
  asset_id          VARCHAR(32)  NOT NULL,
  tenant_id         VARCHAR(26)  NOT NULL,
  org_id            VARCHAR(32)  NULL,
  seq               INT          NOT NULL DEFAULT 0,
  kind              VARCHAR(16)  NOT NULL DEFAULT 'TIME'
                    COMMENT 'CHAPTER 章节 / SEMANTIC 语义 / SPEAKER 说话人 / TIME 时间窗',
  title             VARCHAR(255) NULL,
  text              TEXT         NOT NULL,
  char_count        INT          NOT NULL DEFAULT 0,
  start_ms          INT          NOT NULL DEFAULT 0,
  end_ms            INT          NOT NULL DEFAULT 0,
  speaker           VARCHAR(64)  NULL,
  keyframe_seq      INT          NULL COMMENT '关联关键帧序号',
  keyframe_time_ms  INT          NULL COMMENT '关联关键帧时间',
  transcript_seq    INT          NULL COMMENT '起始转写片段序号',
  model_version     VARCHAR(64)  NULL COMMENT '生成结论的模型/规则版本',
  manual_revision   INT          NOT NULL DEFAULT 0 COMMENT '继承的结论人工修订次数',
  created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (chunk_id),
  KEY idx_video_chunk_asset (asset_id, seq),
  KEY idx_video_chunk_org (tenant_id, org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='混合切片（保留 videoId/起止时间/关键帧/转写片段/模型版本/人工修订）';

CREATE TABLE IF NOT EXISTS video_kb_sync (
  sync_id        VARCHAR(32)  NOT NULL COMMENT '同步记录主键',
  asset_id       VARCHAR(32)  NOT NULL,
  tenant_id      VARCHAR(26)  NOT NULL,
  mode           VARCHAR(16)  NOT NULL DEFAULT 'EXPORT' COMMENT 'EXPORT 导出 / PUSH 推送 / REGISTER 登记映射',
  status         VARCHAR(16)  NOT NULL DEFAULT 'PACKAGED' COMMENT 'PACKAGED 已生成 / PUSHED 已推送 / REGISTERED 已登记 / FAILED 失败',
  format         VARCHAR(16)  NOT NULL DEFAULT 'JSONL',
  knowledgebase_id VARCHAR(128) NULL COMMENT '目标千帆知识库 ID',
  document_id    VARCHAR(128) NULL COMMENT '千帆文档 ID（手工登记或推送回执）',
  chunk_count    INT          NOT NULL DEFAULT 0,
  package_key    VARCHAR(512) NULL COMMENT '同步包对象键（JSONL）',
  package_text   MEDIUMTEXT   NULL COMMENT '同步包内容（JSONL，含视频时间点与知识切片）',
  message        VARCHAR(500) NULL,
  created_by     VARCHAR(64)  NULL,
  created_by_name VARCHAR(128) NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (sync_id),
  KEY idx_video_kb_asset (asset_id, created_at),
  KEY idx_video_kb_doc (tenant_id, document_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='千帆知识库同步包/映射登记（当前千帆客户端无上传接口，不伪造写入）';
