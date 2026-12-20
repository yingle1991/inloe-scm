-- ============================================================
-- 招采数仓 (jd_data) 账号权限改造工单
-- 提交方：金隅数科技术研发中心   日期：2026-09-10
-- 目标库：Apache Doris 2.0.1.1  internal.default_cluster:jd_data
--
-- 执行前提：需 admin 或具 GRANT 权限的 DBA 账号执行
-- 执行顺序：严格按 0 → 5 顺序执行，每步执行后请回显结果
-- 回滚方案：见文末「回滚脚本」
-- ============================================================


-- ========== 0. 现状核查（先执行，回显给我确认） ==========
-- 0.1 现有账号与授权
SHOW GRANTS FOR 'ai_user'@'%';

-- 0.2 现有表清单
SHOW TABLES FROM internal.default_cluster:jd_data;

-- 0.3 现有角色
SHOW ROLES;


-- ========== 1. 创建角色（4 个） ==========
-- 说明：废弃"直接给用户授权"模式，改为角色授权，人员变动只需换角色绑定
CREATE ROLE IF NOT EXISTS zc_analyst;   -- 数科团队分析师：3 张明细表全列
CREATE ROLE IF NOT EXISTS zc_ai_agent;  -- AI 智能体：3 张明细表，配合应用层脱敏
CREATE ROLE IF NOT EXISTS zc_guest;     -- 外部/厂商：仅脱敏视图，无明细表权限
CREATE ROLE IF NOT EXISTS zc_auditor;   -- 审计/纪检专项：全表全列


-- ========== 2. 建脱敏视图（guest 角色唯一可见对象） ==========
-- 思路：guest 不授基表权限，只能查视图；视图内金额转区间、个人信息打码
-- 注意：视图由 admin 创建，guest 仅有视图 SELECT 权，无法绕过

-- 2.1 成交/定标 脱敏视图
CREATE VIEW IF NOT EXISTS internal.default_cluster:jd_data.v_zc_scheme_deal_safe AS
SELECT
    scheme_code,
    scheme_name,
    purchase_method_desc,
    project_name,
    company_name,
    state_desc,
    bu_name,
    bid_area_name,
    create_time,
    purchase_company_name,
    supplier_name,
    product_name,
    category_name,
    quantity,
    -- 金额列：一律转区间，不暴露精确报价与成本
    CASE WHEN tax_total        IS NULL THEN NULL
         WHEN tax_total        < 10000    THEN '<1万'
         WHEN tax_total        < 100000   THEN '1-10万'
         WHEN tax_total        < 500000   THEN '10-50万'
         WHEN tax_total        < 1000000  THEN '50-100万'
         WHEN tax_total        < 5000000  THEN '100-500万'
         WHEN tax_total        < 10000000 THEN '500万-1000万'
         ELSE '>1000万' END AS tax_total_band,
    CASE WHEN deal_tax_total   IS NULL THEN NULL
         WHEN deal_tax_total   < 10000    THEN '<1万'
         WHEN deal_tax_total   < 100000   THEN '1-10万'
         WHEN deal_tax_total   < 500000   THEN '10-50万'
         WHEN deal_tax_total   < 1000000  THEN '50-100万'
         WHEN deal_tax_total   < 5000000  THEN '100-500万'
         WHEN deal_tax_total   < 10000000 THEN '500万-1000万'
         ELSE '>1000万' END AS deal_tax_total_band
FROM internal.default_cluster:jd_data.dwd_zc_scheme_deal_info;

-- 2.2 报价 脱敏视图
CREATE VIEW IF NOT EXISTS internal.default_cluster:jd_data.v_zc_scheme_quote_safe AS
SELECT
    scheme_code,
    scheme_name,
    purchase_method_desc,
    project_name,
    company_name,
    state_desc,
    bu_name,
    create_time,
    purchase_company_name,
    supplier_name,
    supplier_level,
    is_quote,
    qual_status_desc,
    big_class_name,
    mid_class_name,
    small_class_name,
    quantity,
    CASE WHEN tax_total IS NULL THEN NULL
         WHEN tax_total < 10000    THEN '<1万'
         WHEN tax_total < 100000   THEN '1-10万'
         WHEN tax_total < 500000   THEN '10-50万'
         WHEN tax_total < 1000000  THEN '50-100万'
         WHEN tax_total < 5000000  THEN '100-500万'
         WHEN tax_total < 10000000 THEN '500万-1000万'
         ELSE '>1000万' END AS tax_total_band
FROM internal.default_cluster:jd_data.dwd_zc_scheme_quote_info;

-- 2.3 供应商基础信息 脱敏视图（隐去真实姓名与注册地址明细）
CREATE VIEW IF NOT EXISTS internal.default_cluster:jd_data.v_zc_company_base_safe AS
SELECT
    company_code,
    company_name,
    company_type_name,
    city_name,
    district_name,
    business_scope,
    belong_supplier_desc,
    register_type_desc,
    endisable_status_name,
    create_time,
    material_cate_name,
    -- 真实姓名打码（个人信息保护法要求）
    CASE WHEN member_real_name IS NULL THEN NULL
         WHEN LENGTH(member_real_name) <= 1 THEN '*'
         WHEN LENGTH(member_real_name) = 2 THEN CONCAT(LEFT(member_real_name,1), '*')
         ELSE CONCAT(LEFT(member_real_name,1), REPEAT('*', LENGTH(member_real_name)-2),
                     RIGHT(member_real_name,1)) END AS member_real_name_masked
FROM internal.default_cluster:jd_data.dwd_zc_company_base_info;


-- ========== 3. 授权（角色 → 对象） ==========
-- 3.1 analyst / ai_agent：3 张明细表 SELECT
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.dwd_zc_company_base_info TO ROLE zc_analyst;
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.dwd_zc_scheme_deal_info  TO ROLE zc_analyst;
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.dwd_zc_scheme_quote_info TO ROLE zc_analyst;

GRANT SELECT_PRIV ON internal.default_cluster:jd_data.dwd_zc_company_base_info TO ROLE zc_ai_agent;
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.dwd_zc_scheme_deal_info  TO ROLE zc_ai_agent;
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.dwd_zc_scheme_quote_info TO ROLE zc_ai_agent;

-- 3.2 auditor：全部明细表
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.* TO ROLE zc_auditor;

-- 3.3 guest：仅脱敏视图，绝不授基表
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.v_zc_company_base_safe  TO ROLE zc_guest;
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.v_zc_scheme_deal_safe   TO ROLE zc_guest;
GRANT SELECT_PRIV ON internal.default_cluster:jd_data.v_zc_scheme_quote_safe  TO ROLE zc_guest;


-- ========== 4. 建一人一账号（替换共用 ai_user） ==========
-- 密码请 DBA 生成强随机密码（≥16 位，含大小写数字符号），通过独立渠道分别交付
-- 网段限制：仅允许集团办公网 10.66.0.0/16，禁止 '%'
-- 【待补】下列人员清单需数科确认后填入，密码由 DBA 现场生成

-- CREATE USER 'zc_zhangyl'@'10.66.%' IDENTIFIED BY '<DBA生成>' DEFAULT ROLE zc_analyst;
-- CREATE USER 'zc_analyst01'@'10.66.%' IDENTIFIED BY '<DBA生成>' DEFAULT ROLE zc_analyst;
-- CREATE USER 'zc_aiagent'@'10.66.%'  IDENTIFIED BY '<DBA生成>' DEFAULT ROLE zc_ai_agent;
-- CREATE USER 'zc_guest01'@'10.66.%'  IDENTIFIED BY '<DBA生成>' DEFAULT ROLE zc_guest;
-- CREATE USER 'zc_audit01'@'10.66.%'  IDENTIFIED BY '<DBA生成>' DEFAULT ROLE zc_auditor;

-- 4.1 账号安全属性（如版本支持）
-- ALTER USER 'zc_analyst01'@'10.66.%' PASSWORD_EXPIRE INTERVAL 90 DAY;
-- ALTER USER 'zc_analyst01'@'10.66.%' FAILED_LOGIN_ATTEMPTS 5 PASSWORD_LOCK_TIME 1 DAY;


-- ========== 5. 清理（重要） ==========
-- 5.1 回收 ai_user 对元数据库的权限（information_schema 保留，mysql 库回收）
REVOKE SELECT_PRIV ON internal.default_cluster:mysql FROM 'ai_user'@'%';

-- 5.2 回收残留表授权（dwd_zc_company_deal_info 表已不存在，属残留授权）
REVOKE SELECT_PRIV ON internal.default_cluster:jd_data.dwd_zc_company_deal_info FROM 'ai_user'@'%';

-- 5.3 改造过渡期保留 ai_user（绑定 analyst 角色），待一人一账号全部下发后禁用
GRANT zc_analyst TO 'ai_user'@'%';
-- 过渡期结束后执行：
-- ALTER USER 'ai_user'@'%' ACCOUNT UNLOCK;  -- 视情况
-- 或直接 DROP USER 'ai_user'@'%';


-- ========== 6. 验收（执行后回显） ==========
-- SHOW GRANTS FOR ROLE zc_analyst;
-- SHOW GRANTS FOR ROLE zc_guest;
-- SHOW GRANTS FOR ROLE zc_ai_agent;
-- SHOW GRANTS FOR ROLE zc_auditor;
--
-- 验收标准：
--   [ ] zc_guest 对 3 张基表无任何权限，仅对 v_*_safe 视图有 SELECT
--   [ ] zc_analyst 对 jd_data 3 张明细表有 SELECT，无 information_schema/mysql 库权限
--   [ ] ai_user 已无 mysql 库权限、无 dwd_zc_company_deal_info 残留授权
--   [ ] 所有账号 host 限定 10.66.%，无 '%' 通配


-- ========== 回滚脚本（紧急时执行） ==========
-- DROP ROLE IF EXISTS zc_analyst;
-- DROP ROLE IF EXISTS zc_ai_agent;
-- DROP ROLE IF EXISTS zc_guest;
-- DROP ROLE IF EXISTS zc_auditor;
-- DROP VIEW IF EXISTS internal.default_cluster:jd_data.v_zc_scheme_deal_safe;
-- DROP VIEW IF EXISTS internal.default_cluster:jd_data.v_zc_scheme_quote_safe;
-- DROP VIEW IF EXISTS internal.default_cluster:jd_data.v_zc_company_base_safe;
-- GRANT SELECT_PRIV ON internal.default_cluster:mysql TO 'ai_user'@'%';  -- 恢复原状


-- ============================================================
-- 备注
-- 1. 应用层已在 db-reader 技能内置四道闸门（语法/白名单/脱敏/配额+审计），
--    本工单为数据库侧的最小权限落地，两者是叠加关系，不可互相替代。
-- 2. 若 Doris 版本支持 ROW POLICY / DATA MASK（2.1+），建议后续替换视图方案，
--    可实现行级隔离（如按板块 bu_name 限定可见范围），届时另行提工单。
-- 3. 人员离职/转岗时，执行 REVOKE <role> FROM '<user>'@'10.66.%'。
-- ============================================================
