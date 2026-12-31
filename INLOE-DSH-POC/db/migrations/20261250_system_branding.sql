-- 系统品牌文案配置（单行表）：登录页与管理端侧边栏的品牌名称、副标题、登录标题与浏览器标题可在后台自定义
-- 修改后公开接口即时返回，无需重新构建或部署前端

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inloe_system_branding (
  id TINYINT UNSIGNED NOT NULL PRIMARY KEY,
  brand_name VARCHAR(64) NOT NULL,
  logo_text VARCHAR(16) NOT NULL,
  brand_subtitle VARCHAR(64) NOT NULL DEFAULT '',
  login_title VARCHAR(64) NOT NULL,
  login_subtitle VARCHAR(128) NOT NULL DEFAULT '',
  document_title VARCHAR(128) NOT NULL DEFAULT '',
  updated_by VARCHAR(64) NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT IGNORE INTO inloe_system_branding
  (id, brand_name, logo_text, brand_subtitle, login_title, login_subtitle, document_title)
VALUES
  (1, 'INLOE', 'IN', '招投标管理端', '登录管理端', 'AI 招投标数字员工平台 · 管理端', 'INLOE 招投标管理端');
