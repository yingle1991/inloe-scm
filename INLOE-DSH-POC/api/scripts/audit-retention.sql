-- 审计留存清理模板（W3-E3）
--
-- 目标：sys_audit_log 只保留近 N 天（默认 180 天），超期数据按批次删除，避免长事务锁表。
-- 原则：
--   1. 先计数确认再删除，生产务必先 dry-run；
--   2. 单批 LIMIT 1000 左右，循环直到删除行数为 0；
--   3. 只按 at 时间列删除，不按 tenant/action 维度，保证留存策略一致；
--   4. 删除前确认已有导出备份（CSV 或 mysqldump）。
--
-- 脚本入口：api/scripts/audit-retention.sh（本文件仅作 SQL 参考与人工执行模板）。

-- 1) 保留期计数（默认 180 天）
SET @cutoff := NOW() - INTERVAL 180 DAY;
SELECT @cutoff AS cutoff;
SELECT COUNT(*) AS expired_rows
FROM sys_audit_log
WHERE at < @cutoff;

-- 2) 分批删除（在会话中重复执行，直到影响行数为 0）
DELETE FROM sys_audit_log
WHERE at < @cutoff
ORDER BY at
LIMIT 1000;

-- 3) 删除后复核
SELECT COUNT(*) AS remaining_expired
FROM sys_audit_log
WHERE at < @cutoff;

-- 回滚说明：删除不可回滚，只能从删除前的导出行恢复（见 docs/审计留存与导出.md）。
