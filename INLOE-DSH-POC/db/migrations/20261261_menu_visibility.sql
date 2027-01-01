-- 菜单显隐管理员配置（看板#64）：公开公示等菜单显示/隐藏持久化，角色菜单过滤叠加生效
CREATE TABLE IF NOT EXISTS sys_menu_visibility (
  tenant_id VARCHAR(64) NOT NULL,
  menu_key VARCHAR(64) NOT NULL,
  visible TINYINT NOT NULL DEFAULT 1,
  updated_by VARCHAR(64),
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (tenant_id, menu_key)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
