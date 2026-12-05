-- W2-C1 多副本任务归属（MySQL 8.0，执行一次）
-- owner_instance_id / owner_heartbeat_at 由网关维护：
--  * 创建或恢复任务时原子认领；
--  * 持有副本周期心跳续约；
--  * 心跳超过租约即视为孤儿，其他副本可认领并接管恢复。

SET NAMES utf8mb4;

ALTER TABLE gw_task
  ADD COLUMN owner_instance_id  VARCHAR(64)  NULL COMMENT '当前持有副本；多副本恢复按租约判断' AFTER session_ref,
  ADD COLUMN owner_heartbeat_at DATETIME(3)  NULL COMMENT '持有副本最近心跳；过期视为孤儿' AFTER owner_instance_id,
  ADD KEY idx_gw_task_owner (owner_instance_id, owner_heartbeat_at);
