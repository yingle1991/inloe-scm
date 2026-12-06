/**
 * W3 可观测性：GET /metrics（Prometheus 文本）
 * - 不鉴权、单次 store.list() 同时产出任务计数与工具调用累计；
 * - 任务跑完后暴露 gw_tasks_total{state="COMPLETED"}、gw_processes、gw_tool_calls_total；
 * - 状态存储故障时仍 200，输出 # store_error 并跳过状态行。
 */
import test, { after } from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { mkdtempSync } from 'node:fs';
import { rm } from 'node:fs/promises';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

// 插件在模块加载时读取存储根；先指向 tmp 再动态导入网关，避免写入 gateway/data
const ROOT = mkdtempSync(path.join(tmpdir(), `inloe-metrics-${process.pid}-`));
const STORAGE_ROOT = path.join(ROOT, 'files');
process.env.INLOE_STORAGE_ROOT = STORAGE_ROOT;
process.env.INLOE_RESULT_ROOT = path.join(ROOT, 'results');
const { default: createGateway } = await import('../src/server.mjs');
const { default: MockRuntime } = await import('../src/runtime/mock.mjs');
const { MemoryTaskRepository } = await import('../src/store/memory.mjs');
const { isTerminal } = await import('../src/stateMachine.mjs');

after(async () => {
  await rm(ROOT, { recursive: true, force: true });
});

const TENANT = 'tenant_001';
const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。

第五章 评分办法
5.1 技术标满分 60 分。`;

class FailingListRepository extends MemoryTaskRepository {
  async list() {
    throw Object.assign(new Error('metrics test store down'), { code: 'GW_TEST_DB_DOWN' });
  }
}

async function boot(t, { tag, repository = new MemoryTaskRepository() } = {}) {
  const sock = socketPathFor(tag);
  const server = createGateway({
    runtime: new MockRuntime({ stepDelayMs: 5 }),
    repository,
    storageRoot: STORAGE_ROOT,
    ownersRoot: path.join(ROOT, 'owners'),
    scopeRoot: path.join(ROOT, 'scopes'),
    resultRoot: path.join(ROOT, 'results'),
    instanceId: `metrics-${tag}-${randomUUID().slice(0, 6)}`,
    taskTimeoutMs: 30000,
    maxActiveTasksPerTenant: 32,
    ownerLeaseMs: 5000,
  });
  await new Promise((resolve) => server.listen(sock, resolve));
  await server.gateway.ready;
  t.after(async () => {
    server.closeAllConnections?.();
    if (server.listening) await new Promise((resolve) => server.close(resolve));
    cleanupSocket(sock);
  });
  return { server, sock, headers: jsonHeaders(TENANT) };
}

async function createTerminalTask(sock, headers) {
  const uploaded = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: 'fixture.txt', content: FIXTURE },
  });
  assert.equal(uploaded.status, 201);

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: {
      tenantId: TENANT,
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      clientRequestId: `req_metrics_${randomUUID().slice(0, 12)}`,
      input: { fileIds: [uploaded.json.fileId] },
      context: { approvalRequired: false, knowledgeScope: 'project' },
    },
  });
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;

  const deadline = Date.now() + 15000;
  let last = null;
  while (Date.now() < deadline) {
    const res = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    last = res.json;
    if (isTerminal(last.state)) break;
    await new Promise((r) => setTimeout(r, 20));
  }
  assert.ok(isTerminal(last?.state), `任务未到终态：${JSON.stringify(last)}`);
  // approvalRequired=false 时 T3 回传会被插件拒绝，终态可能是 FAILED；指标只关心终态计数
  return { taskId, state: last.state };
}

test('metrics：暴露网关存活、任务状态、进程池与工具调用累计', async (t) => {
  const { sock, headers } = await boot(t, { tag: 'metrics-basic' });
  const { state } = await createTerminalTask(sock, headers);

  // 探针不鉴权：不带任何 tenant 头也返回 200
  const res = await request({ socketPath: sock, path: '/metrics' });
  assert.equal(res.status, 200);
  assert.match(res.headers['content-type'], /^text\/plain/);

  const text = res.text;
  assert.match(text, /^# HELP gw_up Gateway process liveness\n# TYPE gw_up gauge\ngw_up 1\n/);
  assert.match(text, /# TYPE gw_draining gauge\ngw_draining 0\n/);
  assert.match(text, new RegExp(`gw_tasks_total\\{state="${state}"\\} 1\\n`));
  assert.match(text, /gw_processes\{kind="active"\} \d+\n/);
  assert.match(text, /gw_processes\{kind="queued"\} \d+\n/);
  assert.match(text, /# TYPE gw_tool_calls_total counter\n/);
  const toolCalls = Number(text.match(/^gw_tool_calls_total (\d+)$/m)?.[1]);
  assert.ok(Number.isInteger(toolCalls) && toolCalls >= 1, `gw_tool_calls_total 异常：${text}`);

  // 文本以 LF 收尾，便于抓取端逐行解析
  assert.ok(text.endsWith('\n'));
  assert.ok(!text.includes('\r'));
});

test('metrics：状态存储故障时仍 200 并输出 store_error', async (t) => {
  const { sock } = await boot(t, {
    tag: 'metrics-store-error',
    repository: new FailingListRepository(),
  });

  const res = await request({ socketPath: sock, path: '/metrics' });
  assert.equal(res.status, 200);
  assert.match(res.headers['content-type'], /^text\/plain/);
  assert.match(res.text, /# store_error: GW_TEST_DB_DOWN\n/);
  assert.match(res.text, /# TYPE gw_tasks_total gauge\n# store_error:/);
  assert.ok(!res.text.includes('gw_tasks_total{'));
  assert.match(res.text, /# TYPE gw_tool_calls_total counter\ngw_tool_calls_total 0\n/);
});
