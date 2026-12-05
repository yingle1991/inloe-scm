/**
 * MySQL 任务仓储持久化测试（需真实 MySQL，默认跳过）
 * 启用：INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... npm test
 * 覆盖：幂等建任务、原子状态迁移（并发单赢家）、审批/结果落库、新仓储实例恢复。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { MySqlTaskRepository } from '../src/store/mysql.mjs';

const ENABLED = process.env.INLOE_TEST_MYSQL === '1';
const env = { ...process.env };

function task(over = {}) {
  const suffix = randomUUID().replace(/-/g, '').slice(0, 16);
  return {
    taskId: `task_a2_${suffix}`,
    tenantId: 'tenant_a2_test',
    projectId: 'project_a2_test',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_a2_${suffix}`,
    state: 'CREATED',
    stateChangedAt: new Date().toISOString(),
    approvalRequired: false,
    toolAllowlist: ['inloe_project_query'],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: null,
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: null,
    approvals: [],
    createdAt: new Date().toISOString(),
    ...over,
  };
}

async function cleanup(taskIds) {
  const { createConnection } = await import('mysql2/promise');
  const conn = await createConnection({
    host: env.INLOE_DB_HOST ?? '127.0.0.1',
    port: Number(env.INLOE_DB_PORT ?? 3306),
    user: env.INLOE_DB_USER ?? 'root',
    password: env.INLOE_DB_PASSWORD,
    database: env.INLOE_DB_NAME ?? 'inloe',
  });
  try {
    const placeholders = taskIds.map(() => '?').join(',');
    await conn.execute(`DELETE FROM gw_task_approval WHERE task_id IN (${placeholders})`, taskIds);
    await conn.execute(`DELETE FROM gw_task_event WHERE task_id IN (${placeholders})`, taskIds);
    await conn.execute(`DELETE FROM gw_task_execution WHERE task_id IN (${placeholders})`, taskIds);
    await conn.execute(`DELETE FROM gw_task WHERE task_id IN (${placeholders})`, taskIds);
  } finally {
    await conn.end();
  }
}

test('MySQL 仓储：幂等建任务、原子迁移、审批/结果落库并可跨实例恢复', { skip: !ENABLED }, async (t) => {
  const repository = new MySqlTaskRepository({ env });
  const createdIds = [];
  t.after(async () => {
    await cleanup(createdIds);
    await repository.close();
  });

  const primary = task();
  createdIds.push(primary.taskId);
  const created = await repository.createTask(primary);
  assert.equal(created.replayed, false);
  assert.equal(created.task.state, 'CREATED');

  const duplicate = await repository.createTask(task({
    taskId: `task_a2_dup_${randomUUID().replace(/-/g, '').slice(0, 12)}`,
    clientRequestId: primary.clientRequestId,
  }));
  createdIds.push(duplicate.task.taskId);
  assert.equal(duplicate.replayed, true);
  assert.equal(duplicate.task.taskId, primary.taskId);

  await repository.transition(primary.taskId, 'AUTHORIZED');
  await repository.transition(primary.taskId, 'QUEUED');
  await repository.transition(primary.taskId, 'RUNNING');

  const { approval } = await repository.addApproval(primary.taskId, {
    approvalId: `apr_${randomUUID().replace(/-/g, '').slice(0, 12)}`,
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库确认',
    requestedAt: new Date().toISOString(),
    resolved: false,
  });
  const resolved = await repository.resolveApproval(primary.taskId, {
    approvalId: approval.approvalId,
    decision: 'approve',
    reviewerId: 'reviewer_a2',
    reason: '同意',
  });
  assert.equal(resolved.replayed, false);
  const replay = await repository.resolveApproval(primary.taskId, {
    approvalId: approval.approvalId,
    decision: 'approve',
    reviewerId: 'reviewer_a2',
    reason: '同意',
  });
  assert.equal(replay.replayed, true);

  const result = { taskId: primary.taskId, status: 'succeeded', summary: 'A2 结果', clauses: [] };
  await repository.setResult(primary.taskId, result);

  // 模拟进程重启：新仓储实例只依赖数据库
  const recoveredRepo = new MySqlTaskRepository({ env });
  const recovered = await recoveredRepo.getTask(primary.taskId);
  await recoveredRepo.close();
  assert.equal(recovered.state, 'COMPLETED');
  assert.equal(recovered.result.summary, 'A2 结果');
  assert.equal(recovered.approvals.length, 1);
  assert.equal(recovered.approvals[0].resolved, true);
  assert.equal(recovered.approvals[0].decision, 'approve');
  assert.equal(recovered.approvals[0].reviewerId, 'reviewer_a2');

  // 并发迁移：同一目标状态只允许一个赢家
  const racing = task();
  createdIds.push(racing.taskId);
  await repository.createTask(racing);
  const settled = await Promise.allSettled([
    repository.transition(racing.taskId, 'AUTHORIZED'),
    repository.transition(racing.taskId, 'AUTHORIZED'),
  ]);
  assert.equal(settled.filter((r) => r.status === 'fulfilled').length, 1);
  assert.equal(settled.filter((r) => r.status === 'rejected').length, 1);
  const latest = await repository.getTask(racing.taskId);
  assert.equal(latest.state, 'AUTHORIZED');
});

test('MySQL 仓储：审批待办过滤、游标分页与跨项目隔离', { skip: !ENABLED }, async (t) => {
  const repository = new MySqlTaskRepository({ env });
  const ids = [task().taskId, task().taskId, task().taskId];
  t.after(async () => {
    await cleanup(ids);
    await repository.close();
  });

  const seeded = [
    { id: ids[0], projectId: 'project_g1_a', createdBy: 'alice', at: '2026-12-05T01:00:00.000Z' },
    { id: ids[1], projectId: 'project_g1_a', createdBy: 'bob', at: '2026-12-05T01:00:01.000Z' },
    { id: ids[2], projectId: 'project_g1_b', createdBy: 'carol', at: '2026-12-05T01:00:02.000Z' },
  ];
  for (const item of seeded) {
    await repository.createTask(task({ taskId: item.id, projectId: item.projectId, createdBy: item.createdBy }));
    await repository.addApproval(item.id, {
      approvalId: `apr_g1_${item.id.slice(-6)}`,
      tool: 'inloe_result_submit',
      level: 'T3',
      reason: '结果入库确认',
      requestedAt: item.at,
      resolved: false,
    });
  }

  const tenant = seeded[0] ? task().tenantId : '';
  const p1Pending = await repository.listApprovals({
    tenantId: tenant,
    projectId: 'project_g1_a',
    excludeCreator: 'bob',
  });
  assert.deepEqual(p1Pending.items.map((i) => i.approvalId), [`apr_g1_${ids[0].slice(-6)}`]);
  assert.equal(p1Pending.items[0].createdBy, 'alice');

  const page1 = await repository.listApprovals({ tenantId: tenant, projectId: 'project_g1_a', limit: 1 });
  assert.equal(page1.hasMore, true);
  const page2 = await repository.listApprovals({
    tenantId: tenant,
    projectId: 'project_g1_a',
    limit: 1,
    after: { requestedAt: page1.items[0].requestedAt, approvalId: page1.items[0].approvalId },
  });
  assert.equal(page2.hasMore, false);
  assert.notEqual(page2.items[0].approvalId, page1.items[0].approvalId);
  assert.deepEqual(
    [...page1.items, ...page2.items].map((i) => i.approvalId).sort(),
    [`apr_g1_${ids[0].slice(-6)}`, `apr_g1_${ids[1].slice(-6)}`].sort(),
  );

  const otherProject = await repository.listApprovals({ tenantId: tenant, projectId: 'project_g1_b' });
  assert.deepEqual(otherProject.items.map((i) => i.approvalId), [`apr_g1_${ids[2].slice(-6)}`]);

  const byTask = await repository.listApprovals({ tenantId: tenant, taskId: ids[1] });
  assert.deepEqual(byTask.items.map((i) => i.approvalId), [`apr_g1_${ids[1].slice(-6)}`]);
  assert.equal(byTask.items[0].taskId, ids[1]);

  const afterTime = await repository.listApprovals({
    tenantId: tenant,
    requestedAfter: '2026-12-05T01:00:01.000Z',
  });
  assert.deepEqual(afterTime.items.map((i) => i.approvalId), [`apr_g1_${ids[2].slice(-6)}`]);

  const otherTenant = await repository.listApprovals({ tenantId: 'tenant_g1_other' });
  assert.equal(otherTenant.items.length, 0);
});

test('MySQL 仓储：任务归属原子认领、心跳续约与按任务关闭执行记录', { skip: !ENABLED }, async (t) => {
  const repository = new MySqlTaskRepository({ env });
  const ids = [task().taskId, task().taskId];
  t.after(async () => {
    await cleanup(ids);
    await repository.close();
  });

  const created = await repository.createTask(task({ taskId: ids[0] }));
  assert.equal(created.task.ownerInstanceId, null);
  await repository.transition(ids[0], 'AUTHORIZED');
  await repository.transition(ids[0], 'QUEUED');
  const now = new Date().toISOString();
  assert.equal(await repository.claimTask(ids[0], 'inst-a', { at: now }), true);
  let stored = await repository.getTask(ids[0]);
  assert.equal(stored.ownerInstanceId, 'inst-a');
  assert.ok(stored.ownerHeartbeatAt);

  // 心跳新鲜时其他副本不能抢
  assert.equal(
    await repository.claimTask(ids[0], 'inst-b', { at: now, staleBefore: new Date(Date.now() - 60000).toISOString() }),
    false,
  );
  // 心跳过期后允许接管
  const staleBefore = new Date(Date.parse(now) + 1000).toISOString();
  assert.equal(await repository.claimTask(ids[0], 'inst-b', { at: now, staleBefore }), true);
  stored = await repository.getTask(ids[0]);
  assert.equal(stored.ownerInstanceId, 'inst-b');

  await repository.touchTaskOwners('inst-b', new Date(Date.parse(now) + 2000).toISOString());
  stored = await repository.getTask(ids[0]);
  assert.equal(Date.parse(stored.ownerHeartbeatAt), Date.parse(now) + 2000);

  // 执行记录关闭必须限定任务，避免多副本误伤
  await repository.createTask(task({ taskId: ids[1] }));
  await repository.startExecution({ executionId: `exec_c1_${randomUUID().slice(0, 8)}`, taskId: ids[0], runtime: 'mock', startedAt: now });
  await repository.startExecution({ executionId: `exec_c1_${randomUUID().slice(0, 8)}`, taskId: ids[1], runtime: 'mock', startedAt: now });
  assert.equal(await repository.closeOpenExecutions(now, { taskIds: [ids[0]] }), 1);
  assert.equal(await repository.closeOpenExecutions(now, { taskIds: [ids[0]] }), 0);
  assert.equal(await repository.closeOpenExecutions(now, { taskIds: [ids[1]] }), 1);
  assert.equal(await repository.ping(), true);
});

test('MySQL 仓储：未终结任务扫描与遗留执行记录关闭', { skip: !ENABLED }, async (t) => {
  const repository = new MySqlTaskRepository({ env });
  const createdIds = [];
  t.after(async () => {
    await cleanup(createdIds);
    await repository.close();
  });

  const queued = task();
  createdIds.push(queued.taskId);
  await repository.createTask(queued);
  await repository.transition(queued.taskId, 'AUTHORIZED');
  await repository.transition(queued.taskId, 'QUEUED');
  await repository.addApproval(queued.taskId, {
    approvalId: `apr_${randomUUID().replace(/-/g, '').slice(0, 12)}`,
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '待审批',
    requestedAt: new Date().toISOString(),
  });

  const unfinished = await repository.listUnfinished();
  const found = unfinished.find((item) => item.taskId === queued.taskId);
  assert.ok(found);
  assert.equal(found.state, 'QUEUED');
  assert.equal(found.approvals.length, 1);

  const executionId = `exec_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
  await repository.startExecution({
    executionId,
    taskId: queued.taskId,
    sessionRef: `sess_${queued.taskId}`,
    runtime: 'mysql-test',
    pid: null,
    startedAt: new Date().toISOString(),
  });

  // 模拟重启：遗留执行记录按异常退出关闭
  const closed = await repository.closeOpenExecutions();
  assert.ok(closed >= 1);
  assert.equal(await repository.closeOpenExecutions(), 0);
});

test('MySQL 仓储：取消请求与进程退出时间按序落库，可读回', { skip: !ENABLED }, async (t) => {
  const repository = new MySqlTaskRepository({ env });
  const createdIds = [];
  t.after(async () => {
    await cleanup(createdIds);
    await repository.close();
  });

  const target = task();
  createdIds.push(target.taskId);
  await repository.createTask(target);
  await repository.transition(target.taskId, 'AUTHORIZED');
  await repository.transition(target.taskId, 'QUEUED');
  await repository.transition(target.taskId, 'RUNNING');

  const executionId = `exec_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
  await repository.startExecution({
    executionId,
    taskId: target.taskId,
    sessionRef: `sess_${target.taskId}`,
    runtime: 'mysql-test',
    pid: null,
    startedAt: new Date().toISOString(),
  });

  const cancelAt = new Date(Date.now() - 3200).toISOString();
  await repository.markCancelRequested(executionId, cancelAt);
  const midway = await repository.getExecution(executionId);
  assert.equal(midway.cancelRequestedAt, cancelAt);
  assert.equal(midway.processExitedAt, null);
  assert.equal(midway.exitCode, null);

  // 重复写入不应覆盖首次取消时间
  await repository.markCancelRequested(executionId, new Date().toISOString());
  const exitAt = new Date().toISOString();
  await repository.markProcessExited(executionId, { at: exitAt, exitCode: 137 });
  const finished = await repository.getExecution(executionId);
  assert.equal(finished.cancelRequestedAt, cancelAt);
  assert.equal(finished.processExitedAt, exitAt);
  assert.equal(finished.exitCode, 137);
  assert.ok(Date.parse(finished.processExitedAt) >= Date.parse(finished.cancelRequestedAt));

  await repository.finishExecution(executionId, { endedAt: exitAt, exitCode: 137 });
  const closed = await repository.getExecution(executionId);
  assert.equal(closed.endedAt, exitAt);
});

test('MySQL 仓储：取消/完成并发只产生一个终态', { skip: !ENABLED }, async (t) => {
  const repository = new MySqlTaskRepository({ env });
  const createdIds = [];
  t.after(async () => {
    await cleanup(createdIds);
    await repository.close();
  });

  const racing = task();
  createdIds.push(racing.taskId);
  await repository.createTask(racing);
  await repository.transition(racing.taskId, 'AUTHORIZED');
  await repository.transition(racing.taskId, 'QUEUED');
  await repository.transition(racing.taskId, 'RUNNING');

  await Promise.allSettled([
    repository.transition(racing.taskId, 'CANCELLED'),
    repository.setResult(racing.taskId, { status: 'succeeded', summary: '并发完成' }),
  ]);

  const latest = await repository.getTask(racing.taskId);
  assert.ok(['CANCELLED', 'COMPLETED'].includes(latest.state));
  const events = await repository.listEvents(racing.taskId);
  const terminal = events.filter(
    (e) => e.type === 'TASK_STATE_CHANGED' && ['CANCELLED', 'COMPLETED'].includes(e.payload?.to),
  );
  assert.equal(terminal.length, 1);
  assert.equal(
    events.filter((e) => e.type === 'RESULT_READY').length,
    latest.state === 'COMPLETED' ? 1 : 0,
  );
});
