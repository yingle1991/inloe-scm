/**
 * W2-C3 双副本故障演练（本地进程级，替代 K8s 集群演练）
 *
 * 场景：
 *  1) 两副本 A/B 跑 8 个并发任务（mock 运行时），期间 SIGTERM A 并拉起 A2（滚动重启）；
 *  2) SSE 在 A 退出后带 Last-Event-ID 重连 B，校验事件 seq 连续；
 *  3) kill -9 持有 RUNNING 任务的副本，校验另一副本按租约接管并明确失败（GW_RECOVERED_ORPHAN）。
 *
 * 依赖：MySQL（INLOE_DB_*）与 Redis（INLOE_TEST_REDIS_URL）。
 * 用法：
 *   INLOE_DB_PASSWORD=... INLOE_TEST_REDIS_URL=redis://127.0.0.1:6379 node scripts/drill-c3.mjs
 * 输出：docs/W2-C3-演练结果.json；退出码 0 表示演练通过。
 */
import http from 'node:http';
import net from 'node:net';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';

const ROOT = path.resolve(import.meta.dirname, '..'); // gateway 目录
const TENANT = 'tenant_001';
const FIXTURE = '第二章 资格要求\n2.1 投标人须具备市政公用工程施工总承包一级资质。';
const LEASE_MS = 4000;
const DRAIN_MS = 8000;
const TASK_TIMEOUT_MS = 60000;
const REDIS_URL = process.env.INLOE_TEST_REDIS_URL;
const DB_PASSWORD = process.env.INLOE_DB_PASSWORD;

if (!DB_PASSWORD) {
  console.error('缺少 INLOE_DB_PASSWORD；演练需要真实 MySQL');
  process.exit(2);
}
if (!REDIS_URL) {
  console.error('缺少 INLOE_TEST_REDIS_URL；演练需要真实 Redis');
  process.exit(2);
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const headers = { 'content-type': 'application/json', 'x-inloe-tenant': TENANT };

function request(port, method, p, body) {
  return new Promise((resolve, reject) => {
    const data = body === undefined ? null : JSON.stringify(body);
    const req = http.request(
      {
        host: '127.0.0.1',
        port,
        method,
        path: p,
        headers: data ? { ...headers, 'content-length': Buffer.byteLength(data) } : headers,
      },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          let json = null;
          try {
            json = text ? JSON.parse(text) : null;
          } catch {
            /* 保留 text */
          }
          resolve({ status: res.statusCode, text, json });
        });
      },
    );
    req.on('error', reject);
    req.setTimeout(15000, () => req.destroy(new Error('请求超时')));
    if (data) req.write(data);
    req.end();
  });
}

function openSse(port, p, lastEventId) {
  return new Promise((resolve, reject) => {
    const events = [];
    let closed = false;
    const req = http.request(
      {
        host: '127.0.0.1',
        port,
        method: 'GET',
        path: p,
        headers: { accept: 'text/event-stream', ...headers, ...(lastEventId ? { 'last-event-id': lastEventId } : {}) },
      },
      (res) => {
        let buf = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => {
          buf += chunk;
          let i;
          while ((i = buf.indexOf('\n\n')) >= 0) {
            const block = buf.slice(0, i);
            buf = buf.slice(i + 2);
            const line = block.split('\n').find((l) => l.startsWith('data: '));
            if (!line) continue;
            try {
              events.push(JSON.parse(line.slice(6)));
            } catch {
              /* 忽略 */
            }
          }
        });
        res.on('close', () => {
          closed = true;
        });
        resolve({ events, close: () => req.destroy(), isClosed: () => closed });
      },
    );
    req.on('error', reject);
    req.end();
  });
}

async function freePort() {
  const srv = net.createServer();
  await new Promise((resolve) => srv.listen(0, '127.0.0.1', resolve));
  const { port } = srv.address();
  await new Promise((resolve) => srv.close(resolve));
  return port;
}

async function waitHealthy(port, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    try {
      const res = await request(port, 'GET', '/healthz');
      if (res.status === 200) return res.json;
      last = res;
    } catch {
      /* 未监听 */
    }
    await sleep(50);
  }
  throw new Error(`网关 ${port} 启动超时：${last?.status ?? 'unreachable'}`);
}

function spawnGateway({ name, port, roots }) {
  const child = spawn(process.execPath, ['src/index.mjs'], {
    cwd: ROOT,
    env: {
      ...process.env,
      PORT: String(port),
      INLOE_INSTANCE_ID: name,
      HOSTNAME: name,
      INLOE_RUNTIME: 'mock',
      MOCK_STEP_DELAY_MS: '600',
      INLOE_STATE_STORE: 'mysql',
      INLOE_REDIS_URL: REDIS_URL,
      INLOE_RECOVER_ON_START: '1',
      INLOE_OWNER_LEASE_MS: String(LEASE_MS),
      INLOE_DRAIN_TIMEOUT_MS: String(DRAIN_MS),
      INLOE_TASK_TIMEOUT_MS: String(TASK_TIMEOUT_MS),
      INLOE_MAX_ACTIVE_TASKS_PER_TENANT: '16',
      INLOE_STORAGE_ROOT: path.join(roots, 'files'),
      INLOE_FILE_OWNER_ROOT: path.join(roots, 'owners'),
      INLOE_SCOPE_ROOT: path.join(roots, 'scopes'),
      INLOE_RESULT_ROOT: path.join(roots, 'results'),
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const logs = [];
  child.stdout.on('data', (c) => logs.push(String(c)));
  child.stderr.on('data', (c) => logs.push(String(c)));
  return { name, port, child, logs };
}

// 被信号杀死的子进程 exitCode 仍为 null，需同时看 signalCode 才能判定已退出
const isAlive = (child) => child.exitCode == null && child.signalCode == null;

async function stopGateway(gw, signal) {
  if (!isAlive(gw.child)) return gw.child.exitCode ?? 0;
  const started = Date.now();
  gw.child.kill(signal);
  const [code] = await once(gw.child, 'exit');
  gw.exitMs = Date.now() - started;
  return code;
}

async function getTask(port, taskId) {
  const res = await request(port, 'GET', `/internal/agent/tasks/${taskId}`);
  if (res.status !== 200) throw new Error(`查询任务失败 ${res.status} ${res.text}`);
  return res.json;
}

async function waitTask(portFn, taskId, predicate, timeoutMs = 30000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    const port = portFn();
    if (port) {
      try {
        last = await getTask(port, taskId);
        if (predicate(last)) return last;
      } catch {
        /* 端口可能刚切换 */
      }
    }
    await sleep(50);
  }
  throw new Error(`等待任务 ${taskId} 超时：${JSON.stringify(last)}`);
}

async function createTask(port) {
  const up = await request(port, 'POST', '/internal/files', { filename: 'fixture.txt', content: FIXTURE });
  if (up.status !== 201) throw new Error(`上传失败 ${up.status} ${up.text}`);
  const res = await request(port, 'POST', '/internal/agent/tasks', {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_c3_drill_${randomUUID().slice(0, 12)}`,
    input: { fileIds: [up.json.fileId] },
    context: { approvalRequired: true, knowledgeScope: 'project' },
  });
  if (res.status !== 202) throw new Error(`建任务失败 ${res.status} ${res.text}`);
  return res.json.taskId;
}

async function cleanupSql(taskIds) {
  if (taskIds.length === 0) return;
  const { createConnection } = await import('mysql2/promise');
  const conn = await createConnection({
    host: process.env.INLOE_DB_HOST ?? '127.0.0.1',
    port: Number(process.env.INLOE_DB_PORT ?? 3306),
    user: process.env.INLOE_DB_USER ?? 'root',
    password: DB_PASSWORD,
    database: process.env.INLOE_DB_NAME ?? 'inloe',
  });
  try {
    const holders = taskIds.map(() => '?').join(',');
    for (const table of ['gw_task_approval', 'gw_task_event', 'gw_task_execution', 'gw_task']) {
      const [res] = await conn.execute(`DELETE FROM ${table} WHERE task_id IN (${holders})`, taskIds);
      console.log(`[drill] cleanup ${table} affected=${res.affectedRows}`);
    }
  } finally {
    await conn.end();
  }
}

async function main() {
  const roots = await mkdtemp(path.join(tmpdir(), `inloe-c3-drill-${process.pid}-`));
  await mkdir(path.join(roots, 'files'), { recursive: true });
  const taskIds = [];
  const gateways = [];
  const report = {
    at: new Date().toISOString(),
    leaseMs: LEASE_MS,
    drainTimeoutMs: DRAIN_MS,
    rolling: null,
    sse: null,
    kill: null,
    pass: false,
  };

  const portA = await freePort();
  const portB = await freePort();
  let a = spawnGateway({ name: 'drill-a', port: portA, roots });
  let b = spawnGateway({ name: 'drill-b', port: portB, roots });
  gateways.push(a, b);
  await Promise.all([waitHealthy(portA), waitHealthy(portB)]);
  const alivePorts = () => [a, b].filter((g) => isAlive(g.child)).map((g) => g.port);
  const anyPort = () => alivePorts()[0] ?? null;

  // ---- 1) 滚动重启：8 并发任务，SIGTERM A，期间 B 继续服务 ----
  const ids = [];
  for (let i = 0; i < 8; i += 1) ids.push(await createTask(i % 2 === 0 ? portA : portB));
  taskIds.push(...ids);
  const observerTask = ids[0];
  const sse = await openSse(portA, `/internal/agent/tasks/${observerTask}/events`);

  // 自动审批：模拟业务审批人，轮询任一存活副本
  let approveStop = false;
  const approver = (async () => {
    while (!approveStop) {
      const port = anyPort();
      if (port) {
        for (const id of ids) {
          try {
            const task = await getTask(port, id);
            if (task.state !== 'WAITING_APPROVAL') continue;
            const approval = task.approvals.find((x) => !x.resolved);
            if (!approval) continue;
            await request(port, 'POST', `/internal/agent/tasks/${id}/approve`, {
              approvalId: approval.approvalId,
              decision: 'approve',
              reviewerId: 'drill-approver',
              reason: 'drill',
            });
          } catch {
            /* 副本切换中 */
          }
        }
      }
      await sleep(40);
    }
  })();

  await sleep(400);
  // 记录滚动前游标：A 排空期间产生的事件必须在重连后由 B 补齐
  const resumeFrom = sse.events.at(-1)?.eventId ?? null;
  const rollStart = Date.now();
  await stopGateway(a, 'SIGTERM');
  const drainMs = Date.now() - rollStart;
  a = spawnGateway({ name: 'drill-a2', port: portA, roots });
  gateways.push(a);
  await waitHealthy(portA);
  const restartMs = Date.now() - rollStart;

  await Promise.all(
    ids.map((id) =>
      waitTask(anyPort, id, (t) => ['COMPLETED', 'FAILED', 'CANCELLED', 'TIMEOUT'].includes(t.state), 60000),
    ),
  );
  approveStop = true;
  await approver;

  const finals = await Promise.all(ids.map((id) => getTask(anyPort(), id)));
  const completed = finals.filter((t) => t.state === 'COMPLETED').length;
  const recoveredFailed = finals.filter((t) => t.state === 'FAILED' && t.errorCode === 'GW_RECOVERED_ORPHAN').length;
  const lost = finals.filter((t) => !['COMPLETED', 'FAILED', 'CANCELLED', 'TIMEOUT'].includes(t.state)).length;
  let duplicateApprovals = 0;
  for (const id of ids) {
    const res = await request(anyPort(), 'GET', `/internal/agent/tasks/${id}/events?format=json`);
    const resolved = (res.json?.events ?? []).filter((e) => e.type === 'APPROVAL_RESOLVED').length;
    duplicateApprovals += Math.max(0, resolved - 1);
  }

  report.rolling = {
    tasks: ids.length,
    completed,
    recoveredFailed,
    lost,
    duplicateApprovals,
    drainMs,
    restartMs,
  };

  // ---- 2) SSE 断线重连：A 退出后带 Last-Event-ID 连 B，校验 seq 连续 ----
  sse.close();
  const reconnectStart = Date.now();
  const observerFinal = finals[0];
  const replayed = await openSse(portB, `/internal/agent/tasks/${observerTask}/events`, resumeFrom);
  const deadline = Date.now() + 10000;
  while (Date.now() < deadline) {
    const lastId = replayed.events.at(-1)?.eventId;
    if (lastId && lastId === observerFinal.lastEventId) break;
    await sleep(50);
  }
  replayed.close();
  const seqOf = (eventId) => Number(String(eventId ?? '').match(/(\d+)$/)?.[1] ?? 0);
  const missingSeqs = [];
  let prevSeq = seqOf(resumeFrom);
  for (const event of replayed.events) {
    for (let s = prevSeq + 1; s < event.seq; s += 1) missingSeqs.push(s);
    prevSeq = Math.max(prevSeq, event.seq);
  }
  if (prevSeq < seqOf(observerFinal.lastEventId)) {
    for (let s = prevSeq + 1; s <= seqOf(observerFinal.lastEventId); s += 1) missingSeqs.push(s);
  }
  report.sse = {
    taskId: observerTask,
    reconnectedTo: 'drill-b',
    reconnectMs: Date.now() - reconnectStart,
    replayedEvents: replayed.events.length,
    missingSeqs,
  };

  // ---- 3) kill -9：杀死当前持有 RUNNING 任务的副本，另一副本按租约接管并明确失败 ----
  const killTaskId = await createTask(alivePorts()[0]);
  taskIds.push(killTaskId);
  const killOwnerName = isAlive(a.child) ? 'drill-a2' : 'drill-b';
  const killOwner = isAlive(a.child) ? a : b;
  const killSurvivor = killOwner === a ? b : a;
  await waitTask(() => killOwner.port, killTaskId, (t) => t.state === 'RUNNING', 15000);
  const killStart = Date.now();
  await stopGateway(killOwner, 'SIGKILL');
  const killResult = await waitTask(
    () => (isAlive(killSurvivor.child) ? killSurvivor.port : null),
    killTaskId,
    (t) => ['FAILED', 'CANCELLED', 'COMPLETED', 'TIMEOUT'].includes(t.state),
    30000,
  );
  report.kill = {
    taskId: killTaskId,
    killed: killOwnerName,
    takeoverMs: Date.now() - killStart,
    finalState: killResult.state,
    errorCode: killResult.errorCode ?? null,
  };

  report.pass =
    report.rolling.lost === 0 &&
    report.rolling.duplicateApprovals === 0 &&
    report.sse.missingSeqs.length === 0 &&
    report.kill.finalState === 'FAILED' &&
    report.kill.errorCode === 'GW_RECOVERED_ORPHAN';

  const out = path.join(ROOT, '..', 'docs', 'W2-C3-演练结果.json');
  await writeFile(out, `${JSON.stringify(report, null, 2)}\n`);
  console.log(JSON.stringify(report, null, 2));
  console.log(`[drill] 结果写入 ${out}`);

  console.log(
    `[drill] 结束前网关状态 ${gateways.map((g) => `${g.name}:${g.child.exitCode ?? g.child.signalCode}`).join(',')}`,
  );
  for (const gw of [a, b]) if (isAlive(gw.child)) gw.child.kill('SIGTERM');
  await Promise.all(gateways.map((gw) => (isAlive(gw.child) ? once(gw.child, 'exit') : null)));
  console.log(`[drill] 清理 ${taskIds.length} 个任务`);
  await cleanupSql(taskIds);
  await rm(roots, { recursive: true, force: true });
  console.log('[drill] 清理完成');

  if (!report.pass) process.exit(1);
}

main().catch(async (err) => {
  console.error('[drill] 失败', err);
  process.exit(1);
});
