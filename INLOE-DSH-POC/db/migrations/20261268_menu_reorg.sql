-- 菜单按招标/投标重构：清理已合并进 tab 或改名的旧菜单显隐开关；保留的 key 沿用原值
DELETE FROM sys_menu_visibility WHERE menu_key IN (
  'my-reviews', 'new-review', 'issuer-audit', 'coverage', 'price-match', 'price-list',
  'ingest-preview', 'ontology', 'videos', 'app-workshop', 'orgs', 'users', 'models', 'usage',
  'branding', 'menu-admin', 'audit'
);
