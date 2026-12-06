/**
 * W3-G2 审批超时：到期自动拒绝并收敛、关闭时保持原行为、
 * 重启沿用落库时间、与人工审批并发时只有一个生效。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { mkdtemp, rm } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import createGateway from '../src/server.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { S } from '../src/stateMachine.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。`;

async function boot(t, tag, options = {}) {
  const sock = socketPathFor(`at-${tag}`);
  const scopeRoot = await mkdtemp(path.join(tmpdir(), `inloe-at-${tag}-`));
  const server = createGateway({
    runtime: options.runtime ?? new MockRuntime({ stepDelayMs: 2 }),
    scopeRoot,
    ...options,
  });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { sock, headers: jsonHeaders(TENANT), server };
}

function taskBody(over = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req-at-${randomUUID()}`,
    input: { fileIds: [] },
    context: { approvalRequired: true, knowledgeScope: 'project' },
    ...over,
  };
}

async function uploadFixture(sock, headers) {
  const r = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: 'fixture.txt', content: FIXTURE },
  });
  return r.json.fileId;
}

async function waitState(sock, headers, taskId, states, timeoutMs = 4000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const r = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    if (states.includes(r.json.state)) return r.json;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  const last = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
  throw new Error(`等待状态 ${states.join('/')} 超时，当前 ${last.json.state}`);
}

async function eventsOf(sock, headers, taskId) {
  const r = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers });
  return r.json.events;
}

test('审批超时：到期自动拒绝、转 TIMEOUT 并写 SYSTEM 审计', async (t) => {
  const { sock, headers, server } = await boot(t, 'expire', { approvalTimeoutMinutes: 0.002 });
  const fileId = await uploadFixture(sock, headers);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: [fileId] } }),
  });
  const taskId = created.json.taskId;

  const waiting = await waitState(sock, headers, taskId, [S.WAITING_APPROVAL]);
  assert.ok(waiting.approvalTimeoutAt, '进入待审批应记录 approvalTimeoutAt');
  assert.ok(Date.parse(waiting.approvalTimeoutAt) <= Date.parse(waiting.timeoutAt));

  const finished = await waitState(sock, headers, taskId, [S.TIMEOUT]);
  assert.equal(finished.errorCode, 'GW_APPROVAL_TIMEOUT');
  assert.equal(finished.approvals.length, 1);
  assert.equal(finished.approvals[0].resolved, true);
  assert.equal(finished.approvals[0].decision, 'reject');
  assert.equal(finished.approvals[0].reviewerId, 'SYSTEM');
  assert.equal(finished.approvals[0].reason, 'APPROVAL_TIMEOUT');
  assert.equal(finished.approvalTimeoutAt, null);

  const events = await eventsOf(sock, headers, taskId);
  assert.ok(events.some((e) =>
    e.type === 'APPROVAL_RESOLVED'
    && e.payload?.decision === 'reject'
    && e.payload?.reviewerId === 'SYSTEM'
    && e.payload?.reason === 'APPROVAL_TIMEOUT'));
  assert.ok(events.some((e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_APPROVAL_TIMEOUT'));

  const audit = server.gateway.repository.audits.find((a) => a.action === 'APPROVAL_TIMEOUT');
  assert.ok(audit, '应写入 APPROVAL_TIMEOUT 审计');
  assert.equal(audit.tenantId, TENANT);
  assert.equal(audit.actor, 'SYSTEM');
  assert.equal(audit.actorType, 'SYSTEM');
  assert.equal(audit.object, taskId);
  assert.deepEqual(audit.detail.approvalIds, [waiting.approvals[0].approvalId]);
  assert.equal(audit.detail.errorCode, 'GW_APPROVAL_TIMEOUT');
});

test('审批超时：关闭配置时不产生影响，审批保持等待', async (t) => {
  const { sock, headers, server } = await boot(t, 'disabled');
  const fileId = await uploadFixture(sock, headers);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: [fileId] } }),
  });
  const taskId = created.json.taskId;

  const waiting = await waitState(sock, headers, taskId, [S.WAITING_APPROVAL]);
  assert.equal(waiting.approvalTimeoutAt, null);
  await new Promise((resolve) => setTimeout(resolve, 250));

  const current = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
  assert.equal(current.json.state, S.WAITING_APPROVAL);
  assert.equal(server.gateway.repository.audits.length, 0);

  await request({ socketPath: sock, method: 'POST', path: `/internal/agent/tasks/${taskId}/cancel`, headers });
});

function seededWaiting(repository, over = {}) {
  const suffix = randomUUID().replace(/-/g, '').slice(0, 16);
  const at = new Date().toISOString();
  return {
    taskId: `task_at_${suffix}`,
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_at_${suffix}`,
    state: S.CREATED,
    stateChangedAt: at,
    approvalRequired: true,
    toolAllowlist: ['inloe_project_query'],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: new Date(Date.now() + 60000).toISOString(),
    approvalTimeoutAt: null,
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: null,
    approvals: [],
    createdAt: at,
    ...over,
  };
}

function stubRuntime() {
  return {
    name: 'stub',
    async start() {
      throw new Error('审批恢复测试不应启动运行时');
    },
    async invokeTool() {
      throw new Error('审批恢复测试不应调用工具');
    },
    cancel() {},
  };
}

test('重启恢复：沿用落库的审批超时时间，不重新计时', async (t) => {
  const repository = new MemoryTaskRepository();
  const task = seededWaiting(repository);
  await repository.createTask(task);
  await repository.transition(task.taskId, S.AUTHORIZED);
  await repository.transition(task.taskId, S.QUEUED);
  await repository.transition(task.taskId, S.RUNNING);
  await repository.transition(task.taskId, S.WAITING_APPROVAL);
  const approvalId = `apr_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
  await repository.addApproval(task.taskId, {
    approvalId,
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库确认',
    requestedAt: new Date(Date.now() - 10000).toISOString(),
    resolved: false,
  });
  const storedTimeout = new Date(Date.now() + 220).toISOString();
  await repository.setApprovalTimeoutAt(task.taskId, storedTimeout);

  const server = createGateway({
    runtime: stubRuntime(),
    repository,
    recoverOnStart: true,
    approvalTimeoutMinutes: 0.01,
  });
  t.after(() => new Promise((resolve) => server.close(resolve)));
  const summary = await server.gateway.ready;

  assert.deepEqual(summary.approvalWaiting, [task.taskId]);
  const waiting = await repository.getTask(task.taskId);
  assert.equal(waiting.state, S.WAITING_APPROVAL);
  assert.equal(waiting.approvalTimeoutAt, storedTimeout, '恢复不得改写已落库的超时时间');

  const deadline = Date.now() + 3000;
  let finished;
  while (Date.now() < deadline) {
    finished = await repository.getTask(task.taskId);
    if (finished.state !== S.WAITING_APPROVAL) break;
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  assert.equal(finished.state, S.TIMEOUT);
  assert.equal(finished.errorCode, 'GW_APPROVAL_TIMEOUT');
  assert.equal(finished.approvals[0].decision, 'reject');
  assert.equal(finished.approvals[0].reviewerId, 'SYSTEM');
  assert.equal(repository.audits.filter((a) => a.action === 'APPROVAL_TIMEOUT').length, 1);
});

test('重启恢复：落库时间已过期时立即按审批超时收敛', async (t) => {
  const repository = new MemoryTaskRepository();
  const task = seededWaiting(repository);
  await repository.createTask(task);
  await repository.transition(task.taskId, S.AUTHORIZED);
  await repository.transition(task.taskId, S.QUEUED);
  await repository.transition(task.taskId, S.RUNNING);
  await repository.transition(task.taskId, S.WAITING_APPROVAL);
  await repository.addApproval(task.taskId, {
    approvalId: `apr_${randomUUID().replace(/-/g, '').slice(0, 12)}`,
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库确认',
    requestedAt: new Date(Date.now() - 60000).toISOString(),
    resolved: false,
  });
  await repository.setApprovalTimeoutAt(task.taskId, new Date(Date.now() - 1000).toISOString());

  const server = createGateway({
    runtime: stubRuntime(),
    repository,
    recoverOnStart: true,
    approvalTimeoutMinutes: 0.01,
  });
  t.after(() => new Promise((resolve) => server.close(resolve)));
  const summary = await server.gateway.ready;

  assert.deepEqual(summary.timedOut, [task.taskId]);
  const finished = await repository.getTask(task.taskId);
  assert.equal(finished.state, S.TIMEOUT);
  assert.equal(finished.errorCode, 'GW_APPROVAL_TIMEOUT');
  assert.equal(finished.approvals[0].reason, 'APPROVAL_TIMEOUT');
});

test('并发：人工审批与超时只有一个生效，记录保持一致', async (t) => {
  const { sock, headers, server } = await boot(t, 'race', { approvalTimeoutMinutes: 0.001 });
  const fileId = await uploadFixture(sock, headers);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: [fileId] } }),
  });
  const taskId = created.json.taskId;
  const waiting = await waitState(sock, headers, taskId, [S.WAITING_APPROVAL]);

  const approve = await request({
    socketPath: sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/approve`,
    headers,
    body: {
      approvalId: waiting.approvals[0].approvalId,
      decision: 'approve',
      reviewerId: 'approver01',
      reason: '同意入库',
    },
  });
  assert.ok([200, 409].includes(approve.status));

  const finished = await waitState(sock, headers, taskId, [S.COMPLETED, S.TIMEOUT, S.FAILED]);
  const events = await eventsOf(sock, headers, taskId);
  const resolved = events.filter((e) => e.type === 'APPROVAL_RESOLVED');
  assert.equal(resolved.length, 1, '审批只能被处理一次');
  const approval = finished.approvals[0];

  if (approval.decision === 'approve') {
    assert.equal(finished.state, S.COMPLETED);
    assert.equal(approval.reviewerId, 'approver01');
    assert.equal(finished.errorCode, null);
    assert.ok(!events.some((e) => e.payload?.code === 'GW_APPROVAL_TIMEOUT'));
  } else {
    assert.equal(finished.state, S.TIMEOUT);
    assert.equal(finished.errorCode, 'GW_APPROVAL_TIMEOUT');
    assert.equal(approval.reviewerId, 'SYSTEM');
    assert.equal(approval.reason, 'APPROVAL_TIMEOUT');
    assert.ok(events.some((e) => e.payload?.code === 'GW_APPROVAL_TIMEOUT'));
  }
  assert.equal(server.gateway.repository.audits.filter((a) => a.action === 'APPROVAL_TIMEOUT').length,
    approval.decision === 'approve' ? 0 : 1);
});

const MYSQL = process.env.INLOE_TEST_MYSQL === '1';

test('MySQL：审批超时时间落库且审计可回读', { skip: !MYSQL }, async (t) => {
  const { MySqlTaskRepository } = await import('../src/store/mysql.mjs');
  const repository = new MySqlTaskRepository({ env: process.env });
  const suffix = randomUUID().replace(/-/g, '').slice(0, 16);
  const taskId = `task_at_${suffix}`;
  t.after(async () => {
    const { createConnection } = await import('mysql2/promise');
    const conn = await createConnection({
      host: process.env.INLOE_DB_HOST ?? '127.0.0.1',
      port: Number(process.env.INLOE_DB_PORT ?? 3306),
      user: process.env.INLOE_DB_USER ?? 'root',
      password: process.env.INLOE_DB_PASSWORD,
      database: process.env.INLOE_DB_NAME ?? 'inloe',
    });
    try {
      await conn.execute('DELETE FROM sys_audit_log WHERE object = ?', [taskId]);
      await conn.execute('DELETE FROM gw_task_approval WHERE task_id = ?', [taskId]);
      await conn.execute('DELETE FROM gw_task_event WHERE task_id = ?', [taskId]);
      await conn.execute('DELETE FROM gw_task WHERE task_id = ?', [taskId]);
    } finally {
      await conn.end();
    }
    await repository.close();
  });

  await repository.createTask(seededWaiting(repository, { taskId, timeoutAt: new Date(Date.now() + 60000).toISOString() }));
  const storedTimeout = new Date(Date.now() + 1234).toISOString();
  await repository.setApprovalTimeoutAt(taskId, storedTimeout);
  const reopened = new MySqlTaskRepository({ env: process.env });
  const task = await reopened.getTask(taskId);
  await reopened.close();
  assert.equal(task.approvalTimeoutAt, storedTimeout);

  const auditId = await repository.recordAudit({
    tenantId: TENANT,
    actor: 'SYSTEM',
    actorType: 'SYSTEM',
    action: 'APPROVAL_TIMEOUT',
    object: taskId,
    detail: { errorCode: 'GW_APPROVAL_TIMEOUT', approvalIds: ['apr_test'] },
  });
  assert.match(auditId, /^aud_[0-9a-f]{22}$/);

  const { createConnection } = await import('mysql2/promise');
  const conn = await createConnection({
    host: process.env.INLOE_DB_HOST ?? '127.0.0.1',
    port: Number(process.env.INLOE_DB_PORT ?? 3306),
    user: process.env.INLOE_DB_USER ?? 'root',
    password: process.env.INLOE_DB_PASSWORD,
    database: process.env.INLOE_DB_NAME ?? 'inloe',
  });
  try {
    const [rows] = await conn.execute(
      'SELECT actor, actor_type, action, detail FROM sys_audit_log WHERE audit_id = ?',
      [auditId],
    );
    assert.equal(rows.length, 1);
    assert.equal(rows[0].actor, 'SYSTEM');
    assert.equal(rows[0].actor_type, 'SYSTEM');
    assert.equal(rows[0].action, 'APPROVAL_TIMEOUT');
    const detail = typeof rows[0].detail === 'string' ? JSON.parse(rows[0].detail) : rows[0].detail;
    assert.equal(detail.errorCode, 'GW_APPROVAL_TIMEOUT');
  } finally {
    await conn.end();
  }
});
