/**
 * W2-B4 并发压测：真实网关进程 + fake DSH 子进程（每任务一进程）
 *
 * 指标：建任务到终态 P50/P95/Max、成功率、取消时延、网关/子进程 RSS、
 *       子进程数与僵尸进程数、冷启动与就绪时间。
 *
 * 用法：
 *   node scripts/load-test.mjs                        # 8 并发 60s（快速冒烟）
 *   node scripts/load-test.mjs --concurrency=16 --duration=30m --cancel-ratio=0.1
 * 输出：docs/W2-压测结果.json；退出码 0 表示通过。
 */
import http from 'node:http';
import net from 'node:net';
import path from 'node:path';
import { spawn, execFileSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, mkdir, writeFile, rm, readFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';

const ROOT = path.resolve(import.meta.dirname, '..');
const FIXTURE = path.join(ROOT, 'test', 'fixtures', 'fake-dsh.mjs');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const args = {};
for (const raw of process.argv.slice(2)) {
  const m = raw.match(/^--([^=]+)=(.*)$/);
  if (m) args[m[1]] = m[2];
}
const intArg = (name, fallback) => {
  const n = Number(args[name]);
  return Number.isInteger(n) && n > 0 ? n : fallback;
};
const parseDuration = (value, fallback) => {
  if (!value) return fallback;
  const m = String(value).match(/^(\d+)(ms|s|m|h)?$/);
  if (!m) return fallback;
  const unit = { ms: 1, s: 1000, m: 60000, h: 3600000 }[m[2] ?? 's'];
  return Number(m[1]) * unit;
};

const CONCURRENCY = intArg('concurrency', 8);
const DURATION_MS = parseDuration(args.duration, 60000);
const CANCEL_RATIO = Math.min(0.9, Math.max(0, Number(args['cancel-ratio'] ?? 0.1)));
const WORK_MS = intArg('work-ms', 300);
const MAX_PROCESSES = intArg('max-processes', 8);
const PER_TENANT = intArg('per-tenant', 4);
const TENANTS = Math.min(2, intArg('tenants', 1));
const MAX_TASKS = intArg('max-tasks', 0); // 0 表示按持续时间不限量；真实 DSH 冒烟用 1~2
const REAL_DSH = args.runtime === 'real';
const POLL_TIMEOUT_MS = REAL_DSH ? 300000 : 60000;
const OUT = args.out
  ? path.resolve(ROOT, args.out)
  : path.resolve(ROOT, '..', 'docs', 'W2-压测结果.json');

const TENANT_SPECS = [
  { tenantId: 'tenant_001', projectId: 'project_001' },
  { tenantId: 'tenant_002', projectId: 'project_101' },
];

function request(port, method, p, body, headers = {}) {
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
            /* 保留文本 */
          }
          resolve({ status: res.statusCode, json, text });
        });
      },
    );
    req.on('error', reject);
    req.setTimeout(15000, () => req.destroy(new Error('请求超时')));
    if (data) req.write(data);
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

async function waitHealthy(port, timeoutMs = 20000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const res = await request(port, 'GET', '/healthz');
      if (res.status === 200) return;
    } catch {
      /* 未监听 */
    }
    await sleep(50);
  }
  throw new Error(`网关启动超时：${port}`);
}

function percentile(values, p) {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[idx];
}

function rssKbOfTree(gatewayPid) {
  try {
    const out = execFileSync('ps', ['-axo', 'pid=,ppid=,rss='], { encoding: 'utf8' });
    let gateway = 0;
    let children = 0;
    let childCount = 0;
    for (const line of out.split('\n')) {
      const [pid, ppid, rss] = line.trim().split(/\s+/).map(Number);
      if (!Number.isFinite(pid)) continue;
      if (pid === gatewayPid) gateway = rss;
      if (ppid === gatewayPid) {
        children += rss;
        childCount += 1;
      }
    }
    return { gatewayKb: gateway, childrenKb: children, childCount };
  } catch {
    return { gatewayKb: 0, childrenKb: 0, childCount: 0 };
  }
}

async function readDshLog(logPath) {
  const text = await readFile(logPath, 'utf8').catch(() => '');
  return text
    .split('\n')
    .filter(Boolean)
    .map((line) => {
      try {
        return JSON.parse(line);
      } catch {
        return null;
      }
    })
    .filter(Boolean);
}

const isAlive = (pid) => {
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
};

async function main() {
  const startedAt = Date.now();
  const roots = await mkdtemp(path.join(tmpdir(), `inloe-load-${process.pid}-`));
  await mkdir(path.join(roots, 'files'), { recursive: true });
  const logPath = path.join(roots, 'dsh.log');
  const port = await freePort();

  const gatewayEnv = {
    ...process.env,
    PORT: String(port),
    INLOE_INSTANCE_ID: 'load-gw',
    INLOE_RUNTIME: 'dsh',
    INLOE_STATE_STORE: 'memory',
    INLOE_DSH_MAX_PROCESSES: String(MAX_PROCESSES),
    INLOE_DSH_MAX_PROCESSES_PER_TENANT: String(PER_TENANT),
    INLOE_DSH_QUEUE_TIMEOUT_MS: '30000',
    INLOE_MAX_ACTIVE_TASKS_PER_TENANT: String(Math.max(16, CONCURRENCY * 4 + 32)),
    INLOE_TASK_TIMEOUT_MS: String(REAL_DSH ? 600000 : Math.max(60000, WORK_MS * 10)),
    INLOE_RECOVER_ON_START: '0',
    INLOE_DRAIN_TIMEOUT_MS: '5000',
    INLOE_STORAGE_ROOT: path.join(roots, 'files'),
    INLOE_FILE_OWNER_ROOT: path.join(roots, 'owners'),
    INLOE_SCOPE_ROOT: path.join(roots, 'scopes'),
    INLOE_RESULT_ROOT: path.join(roots, 'results'),
  };
  if (REAL_DSH) {
    // 真实 DSH：沿用本机 .dsh-home 凭据，不注入 fake 参数
    delete gatewayEnv.DSH_BIN;
    delete gatewayEnv.DSH_HOME;
    delete gatewayEnv.FAKE_DSH_MODE;
    delete gatewayEnv.FAKE_DSH_LOG;
    delete gatewayEnv.FAKE_DSH_DELAY_MS;
  } else {
    Object.assign(gatewayEnv, {
      DSH_BIN: FIXTURE,
      FAKE_DSH_MODE: 'ok',
      FAKE_DSH_DELAY_MS: String(WORK_MS),
      FAKE_DSH_LOG: logPath,
    });
  }
  const gateway = spawn(process.execPath, ['src/index.mjs'], {
    cwd: ROOT,
    env: gatewayEnv,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const gatewayLogs = [];
  gateway.stdout.on('data', (c) => gatewayLogs.push(String(c)));
  gateway.stderr.on('data', (c) => gatewayLogs.push(String(c)));

  await waitHealthy(port);
  const readyMs = Date.now() - startedAt;

  const latencies = [];
  const cancelLatencies = [];
  const errors = [];
  let created = 0;
  let completed = 0;
  let failed = 0;
  let canceled = 0;
  let firstRunMs = null;
  let rssPeak = { gatewayKb: 0, childrenKb: 0, childCount: 0 };

  const rssTimer = setInterval(() => {
    const sample = rssKbOfTree(gateway.pid);
    rssPeak = {
      gatewayKb: Math.max(rssPeak.gatewayKb, sample.gatewayKb),
      childrenKb: Math.max(rssPeak.childrenKb, sample.childrenKb),
      childCount: Math.max(rssPeak.childCount, sample.childCount),
    };
  }, 1000);
  rssTimer.unref?.();

  const headersFor = (spec) => ({ 'content-type': 'application/json', 'x-inloe-tenant': spec.tenantId });

  // 真实 DSH 无输入会按规则拒答并落 FAILED，冒烟需先按租户注入一份最小招标片段
  const realFilesByTenant = new Map();
  if (REAL_DSH) {
    for (const spec of TENANT_SPECS.slice(0, TENANTS)) {
      const seeded = await request(
        port,
        'POST',
        '/internal/files',
        {
          filename: '招标文件片段.txt',
          content:
            '第二章 资格要求\n2.1 投标人须具备市政公用工程施工总承包一级资质。\n第三章 评标办法\n3.1 技术标采用暗标。\n第四章 合同条款\n4.1 工期 30 日历天，验收后付 90%，质保金 10%。',
        },
        headersFor(spec),
      );
      if (seeded.status === 201) realFilesByTenant.set(spec.tenantId, [seeded.json.fileId]);
      else errors.push(`seed ${spec.tenantId} ${seeded.status} ${seeded.json?.error?.code ?? ''}`);
    }
  }

  async function runOne(index) {
    const spec = TENANT_SPECS[index % TENANTS];
    const headers = headersFor(spec);
    const t0 = Date.now();
    const res = await request(
      port,
      'POST',
      '/internal/agent/tasks',
      {
        tenantId: spec.tenantId,
        projectId: spec.projectId,
        taskType: 'BID_DOCUMENT_ANALYSIS',
        agentProfile: 'bid-analysis',
        clientRequestId: `req_load_${randomUUID().slice(0, 12)}`,
        input: { fileIds: realFilesByTenant.get(spec.tenantId) ?? [] },
        context: { approvalRequired: false, knowledgeScope: 'project' },
      },
      headers,
    );
    if (res.status !== 202) {
      failed += 1;
      errors.push(`create ${res.status} ${res.json?.error?.code ?? res.text.slice(0, 80)}`);
      return;
    }
    created += 1;
    const taskId = res.json.taskId;
    const shouldCancel = Math.random() < CANCEL_RATIO;
    let cancelAt = null;
    let cancelSent = false;
    let sawRunning = false;
    const approved = new Set();

    const deadline = Date.now() + POLL_TIMEOUT_MS;
    for (;;) {
      if (Date.now() > deadline) {
        failed += 1;
        errors.push(`poll timeout ${taskId}`);
        return;
      }
      const poll = await request(port, 'GET', `/internal/agent/tasks/${taskId}`, undefined, headers);
      if (poll.status !== 200) {
        failed += 1;
        errors.push(`get ${poll.status} ${poll.json?.error?.code ?? ''}`);
        return;
      }
      const task = poll.json;
      // 真实 DSH 会停在 T3 结果写入审批；压测关注时延与稳定性，自动审批避免轮询空转
      if (REAL_DSH && task.state === 'WAITING_APPROVAL') {
        const pending = (task.approvals ?? []).find((a) => !a.resolved && !approved.has(a.approvalId));
        if (pending) {
          approved.add(pending.approvalId);
          await request(
            port,
            'POST',
            `/internal/agent/tasks/${taskId}/approve`,
            { approvalId: pending.approvalId, decision: 'approve', reviewerId: 'load-test' },
            headers,
          );
        }
      }
      if (task.state === 'RUNNING') {
        if (firstRunMs == null) firstRunMs = Date.now() - t0;
        if (!sawRunning) sawRunning = true;
        if (shouldCancel && !cancelSent) {
          cancelSent = true;
          cancelAt = Date.now();
          await request(port, 'POST', `/internal/agent/tasks/${taskId}/cancel`, undefined, headers);
        }
      }
      if (['COMPLETED', 'FAILED', 'CANCELLED', 'TIMEOUT'].includes(task.state)) {
        if (task.state === 'COMPLETED') {
          // 结果必须归属本任务，防止并发下串会话（真实 DSH 结果若未带 taskId 不做严格判定）
          const rid = task.result?.taskId;
          if (rid == null ? !REAL_DSH : rid !== taskId) {
            failed += 1;
            errors.push(`cross-talk ${taskId} <- ${rid ?? 'null'}`);
          } else {
            completed += 1;
          }
        } else if (task.state === 'CANCELLED') canceled += 1;
        else {
          failed += 1;
          errors.push(`${task.state} ${task.errorCode ?? 'unknown'} ${taskId}`);
        }
        latencies.push(Date.now() - t0);
        if (cancelSent) cancelLatencies.push(Date.now() - cancelAt);
        return;
      }
      await sleep(50);
    }
  }

  const inFlight = new Set();
  let index = 0;
  const stopAt = Date.now() + DURATION_MS;
  while (Date.now() < stopAt && (MAX_TASKS === 0 || index < MAX_TASKS)) {
    while (inFlight.size < CONCURRENCY && (MAX_TASKS === 0 || index < MAX_TASKS)) {
      const p = runOne(index).finally(() => inFlight.delete(p));
      index += 1;
      inFlight.add(p);
    }
    await sleep(10);
  }
  await Promise.allSettled([...inFlight]);

  clearInterval(rssTimer);
  const measuredAt = Date.now() - startedAt;

  gateway.kill('SIGTERM');
  await once(gateway, 'exit').catch(() => {});
  await sleep(500);

  const entries = await readDshLog(logPath);
  const startedPids = entries.filter((e) => e.event === 'start').map((e) => e.pid);
  const exitedPids = new Set(entries.filter((e) => e.event === 'exit').map((e) => e.pid));
  const notExited = startedPids.filter((pid) => !exitedPids.has(pid));
  const zombies = notExited.filter((pid) => isAlive(pid));

  const report = {
    at: new Date().toISOString(),
    runtime: REAL_DSH ? 'dsh-real' : 'fake-dsh',
    concurrency: CONCURRENCY,
    durationMs: DURATION_MS,
    workMs: WORK_MS,
    maxProcesses: MAX_PROCESSES,
    maxProcessesPerTenant: PER_TENANT,
    tenants: TENANTS,
    cancelRatio: CANCEL_RATIO,
    tasks: { created, completed, failed, canceled },
    // 主动取消不计入成功分母；成功率反映"未取消失败"的真实完成比例
    successRate: created - canceled === 0 ? 0 : Number((completed / (created - canceled)).toFixed(4)),
    latencyMs: {
      p50: percentile(latencies, 50),
      p95: percentile(latencies, 95),
      max: latencies.length ? Math.max(...latencies) : 0,
    },
    cancelLatencyMs: {
      count: cancelLatencies.length,
      p95: percentile(cancelLatencies, 95),
      max: cancelLatencies.length ? Math.max(...cancelLatencies) : 0,
    },
    state: {
      readyMs,
      firstRunMs,
      measuredMs: measuredAt,
    },
    rss: {
      gatewayMb: Number((rssPeak.gatewayKb / 1024).toFixed(1)),
      dshChildrenSumMb: Number((rssPeak.childrenKb / 1024).toFixed(1)),
      peakChildCount: rssPeak.childCount,
    },
    processes: { started: startedPids.length, exited: exitedPids.size, notExited: notExited.length, zombies: zombies.length },
    errors: errors.slice(0, 20),
    pass: failed === 0 && zombies.length === 0 && (cancelLatencies.length === 0 || percentile(cancelLatencies, 95) <= 5000),
  };

  await mkdir(path.dirname(OUT), { recursive: true });
  await writeFile(OUT, `${JSON.stringify(report, null, 2)}\n`);
  console.log(JSON.stringify(report, null, 2));
  console.log(`[load] 结果写入 ${OUT}`);

  await rm(roots, { recursive: true, force: true });
  if (!report.pass) {
    console.error('[load] 未通过：存在失败任务、僵尸进程或取消时延超限');
    console.error(gatewayLogs.join('').slice(-2000));
    process.exit(1);
  }
}

main().catch((err) => {
  console.error('[load] 失败', err);
  process.exit(1);
});
