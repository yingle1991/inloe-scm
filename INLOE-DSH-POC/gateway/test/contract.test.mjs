/**
 * 网关契约测试（node:test，零依赖，走 UDS 真实 HTTP 层）
 * 覆盖：状态机合法性、租户/项目/工具白名单边界、幂等、审批幂等、事件 seq 连续、取消、失败路径。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { mkdir, rm, writeFile } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { S, canTransition, assertTransition } from '../src/stateMachine.mjs';
import { assertSeqContinuous } from '../src/events.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。
\f第三章 评标办法
3.1 技术标采用暗标。`;

async function boot(t, tag) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-scopes-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  const server = createGateway({
    runtime: new MockRuntime({ stepDelayMs: 10 }),
    // 不覆盖 storageRoot：与插件默认的 process.cwd()/data/files 保持一致，否则解析器读不到上传文件
    scopeRoot,
  });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { server, sock, headers: jsonHeaders(TENANT) };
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

function taskBody(over = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req-${Math.random().toString(36).slice(2)}`,
    input: { fileIds: [] },
    context: { approvalRequired: false, knowledgeScope: 'project' },
    ...over,
  };
}

test('状态机：合法迁移通过，非法迁移被拒', () => {
  assert.equal(canTransition(S.CREATED, S.AUTHORIZED), true);
  assert.equal(canTransition(S.CREATED, S.RUNNING), false);
  assert.equal(canTransition(S.COMPLETED, S.RUNNING), false);
  assert.throws(
    () => assertTransition(S.COMPLETED, S.RUNNING),
    (err) => err.code === 'GW_STATE_CONFLICT' && /非法迁移/.test(err.message),
  );
});

test('边界：租户不一致返回 403 GW_TENANT_MISMATCH', async (t) => {
  const { sock } = await boot(t, 'tenant');
  const r = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers: jsonHeaders('tenant_999'),
    body: taskBody(),
  });
  assert.equal(r.status, 403);
  assert.equal(r.json.error.code, 'GW_TENANT_MISMATCH');
});

test('边界：越项目返回 403 GW_PROJECT_FORBIDDEN', async (t) => {
  const { sock, headers } = await boot(t, 'proj');
  const r = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ projectId: 'project_101' }),
  });
  assert.equal(r.status, 403);
  assert.equal(r.json.error.code, 'GW_PROJECT_FORBIDDEN');
});

test('边界：工具不在白名单返回 400 GW_TOOL_NOT_ALLOWED', async (t) => {
  const { sock, headers } = await boot(t, 'tool');
  const r = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ context: { toolAllowlist: ['shell_exec'], approvalRequired: false } }),
  });
  assert.equal(r.status, 400);
  assert.equal(r.json.error.code, 'GW_TOOL_NOT_ALLOWED');
});

test('幂等：同一 clientRequestId 返回同一任务', async (t) => {
  const { sock, headers } = await boot(t, 'idem');
  const body = taskBody({ clientRequestId: 'req-fixed-1' });
  const a = await request({ socketPath: sock, method: 'POST', path: '/internal/agent/tasks', headers, body });
  const b = await request({ socketPath: sock, method: 'POST', path: '/internal/agent/tasks', headers, body });
  assert.equal(a.status, 202);
  assert.equal(a.json.taskId, b.json.taskId);
  assert.equal(b.json.replayed, true);
});

test('审批：重复提交同一 approvalId 幂等，事件 seq 连续', async (t) => {
  const { sock, server, headers } = await boot(t, 'approval');
  const fileId = await uploadFixture(sock, headers);

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: [fileId] }, context: { approvalRequired: true, knowledgeScope: 'project' } }),
  });
  const taskId = created.json.taskId;

  let approvalId = null;
  for (let i = 0; i < 80 && !approvalId; i += 1) {
    const t2 = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    approvalId = t2.json.approvals.find((a) => !a.resolved)?.approvalId ?? null;
    if (!approvalId) await new Promise((r) => setTimeout(r, 15));
  }
  assert.ok(approvalId, '应产生审批请求');

  const waiting = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
  assert.equal(waiting.json.state, 'WAITING_APPROVAL');

  const payload = { approvalId, decision: 'approve', reviewerId: 'reviewer_1', reason: 'ok' };
  const first = await request({
    socketPath: sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/approve`,
    headers,
    body: payload,
  });
  const second = await request({
    socketPath: sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/approve`,
    headers,
    body: payload,
  });
  assert.equal(first.status, 200);
  assert.equal(second.json.replayed, true);

  const events = await server.gateway.bus.history(taskId);
  assert.ok(events.length > 6, `事件数应大于 6，实际 ${events.length}`);
  assertSeqContinuous(events);
});

test('文件沙箱：引用不存在文件在入队前被拒', async (t) => {
  const { sock, headers } = await boot(t, 'fail');
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: ['file_ffffffffffff.txt'] } }),
  });
  assert.equal(created.status, 404);
  assert.equal(created.json.error.code, 'SANDBOX_FILE_NOT_FOUND');
});

test('文件沙箱：路径穿越的文件 ID 被拒', async (t) => {
  const { sock, headers } = await boot(t, 'traversal');
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: ['../../etc/passwd'] } }),
  });
  assert.equal(created.status, 400);
  assert.equal(created.json.error.code, 'SANDBOX_INVALID_FILE_ID');
});

test('文件沙箱：上传文件名含路径被拒', async (t) => {
  const { sock, headers } = await boot(t, 'badname');
  const up = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: '../evil.txt', content: 'x' },
  });
  assert.equal(up.status, 400);
  assert.equal(up.json.error.code, 'GW_INVALID_FILENAME');
});

test('上传归属：缺少调用方租户身份被拒', async (t) => {
  const { sock } = await boot(t, 'noowner');
  const up = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers: { 'content-type': 'application/json' },
    body: { filename: 'fixture.txt', content: FIXTURE },
  });
  assert.equal(up.status, 403);
  assert.equal(up.json.error.code, 'GW_TENANT_MISMATCH');
});

test('上传归属：请求体租户与调用方不一致被拒', async (t) => {
  const { sock } = await boot(t, 'upmis');
  const up = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers: jsonHeaders(TENANT),
    body: { filename: 'fixture.txt', content: FIXTURE, tenantId: 'tenant_002' },
  });
  assert.equal(up.status, 403);
  assert.equal(up.json.error.code, 'GW_TENANT_MISMATCH');
});

test('上传归属：跨租户引用文件被拒', async (t) => {
  const { sock, headers } = await boot(t, 'cross');
  const fileId = await uploadFixture(sock, headers);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers: jsonHeaders('tenant_002'),
    body: taskBody({ tenantId: 'tenant_002', projectId: 'project_101', input: { fileIds: [fileId] } }),
  });
  assert.equal(created.status, 403);
  assert.equal(created.json.error.code, 'GW_FILE_FORBIDDEN');
});

test('上传归属：无归属元数据的存量文件被拒', async (t) => {
  const { sock, headers } = await boot(t, 'orphan');
  const storageRoot = path.resolve(process.cwd(), 'data/files');
  await mkdir(storageRoot, { recursive: true });
  const fileId = `file_orphan${process.pid}.txt`;
  const filePath = path.join(storageRoot, fileId);
  await writeFile(filePath, 'orphan', 'utf8');
  t.after(() => rm(filePath, { force: true }));

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: [fileId] } }),
  });
  assert.equal(created.status, 403);
  assert.equal(created.json.error.code, 'GW_FILE_FORBIDDEN');
});

test('取消：运行中任务可转 CANCELLED 并进入终态', async (t) => {
  const { sock, headers } = await boot(t, 'cancel');
  const created = await request({ socketPath: sock, method: 'POST', path: '/internal/agent/tasks', headers, body: taskBody() });
  const canceled = await request({
    socketPath: sock,
    method: 'POST',
    path: `/internal/agent/tasks/${created.json.taskId}/cancel`,
    headers,
  });
  assert.equal(canceled.status, 200);
  assert.ok(['CANCELLED', 'COMPLETED'].includes(canceled.json.state));
});