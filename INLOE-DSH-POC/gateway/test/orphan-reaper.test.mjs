import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import {
  isDshCommand,
  isProcessAlive,
  listProcesses,
  readProcessEnv,
  reapOrphanDshProcesses,
} from '../src/runtime/orphanReaper.mjs';

const fixture = (name) => fileURLToPath(new URL(`./fixtures/${name}`, import.meta.url));
const sleeper = fixture('watchdog-sleeper.mjs');

function killQuiet(pid) {
  if (!pid) return;
  try {
    process.kill(pid, 'SIGKILL');
  } catch {
    /* 已退出 */
  }
}

async function waitFor(predicate, timeoutMs = 6000, intervalMs = 100) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return true;
    await new Promise((resolve) => setTimeout(resolve, intervalMs));
  }
  return false;
}

function readFirstLine(stream, timeoutMs = 5000) {
  return new Promise((resolve, reject) => {
    let buffer = '';
    const timer = setTimeout(() => reject(new Error('读取子进程输出超时')), timeoutMs);
    stream.setEncoding('utf8');
    stream.on('data', (chunk) => {
      buffer += chunk;
      const idx = buffer.indexOf('\n');
      if (idx < 0) return;
      clearTimeout(timer);
      resolve(buffer.slice(0, idx).trim());
    });
    stream.on('error', (err) => {
      clearTimeout(timer);
      reject(err);
    });
  });
}

async function spawnOrphan(ownerPid) {
  const launcher = spawn(process.execPath, [fixture('orphan-launcher.mjs'), sleeper, String(ownerPid)], {
    stdio: ['ignore', 'pipe', 'ignore'],
  });
  const line = await readFirstLine(launcher.stdout);
  const pid = Number(line);
  await new Promise((resolve) => launcher.on('exit', resolve));
  return pid;
}

async function waitUntilReparented(pid, timeoutMs = 4000) {
  return waitFor(async () => {
    const processes = await listProcesses();
    const proc = processes.find((p) => p.pid === pid);
    return proc ? proc.ppid === 1 : false;
  }, timeoutMs);
}

function postJson(port, path, body, headers = {}) {
  const payload = JSON.stringify(body);
  return new Promise((resolve, reject) => {
    const req = http.request(
      {
        host: '127.0.0.1',
        port,
        path,
        method: 'POST',
        headers: {
          'content-type': 'application/json',
          'content-length': Buffer.byteLength(payload),
          ...headers,
        },
      },
      (res) => {
        const chunks = [];
        res.on('data', (chunk) => chunks.push(chunk));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          let json = null;
          try {
            json = JSON.parse(text);
          } catch {
            /* 保留文本 */
          }
          resolve({ status: res.statusCode, json, text });
        });
      },
    );
    req.on('error', reject);
    req.end(payload);
  });
}

test('isDshCommand 只认 DSH 入口', () => {
  assert.equal(isDshCommand(`/usr/bin/node ${sleeper} --profile sdk`, { dshBin: sleeper }), true);
  assert.equal(
    isDshCommand('/usr/bin/node /app/dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js --profile sdk'),
    true,
  );
  assert.equal(isDshCommand('/usr/bin/node /srv/app/server.mjs --profile sdk'), true);
  assert.equal(isDshCommand('/usr/bin/node /srv/app/server.mjs'), false);
  assert.equal(isDshCommand(''), false);
});

test('watchdog 在网关被 SIGKILL 后清杀已登记子进程', async () => {
  const parent = spawn(process.execPath, [fixture('watchdog-parent.mjs')], {
    stdio: ['ignore', 'pipe', 'ignore'],
  });
  const parentExited = new Promise((resolve) => parent.on('exit', resolve));
  const info = JSON.parse(await readFirstLine(parent.stdout));
  assert.ok(isProcessAlive(info.childPid), 'fixture 子进程应存活');
  assert.ok(isProcessAlive(info.parentPid), 'fixture 网关应存活');

  try {
    process.kill(info.parentPid, 'SIGKILL');
    await parentExited;
    const reaped = await waitFor(() => !isProcessAlive(info.childPid), 6000);
    assert.equal(reaped, true, '网关被强杀后，看门狗应杀掉登记的子进程');
  } finally {
    killQuiet(info.childPid);
    killQuiet(info.parentPid);
  }
});

test('启动清扫：owner 已死的孤儿被回收，owner 存活的不动', async () => {
  const owner = spawn(process.execPath, [sleeper], { stdio: 'ignore' });
  const ownerExited = new Promise((resolve) => owner.on('exit', resolve));
  const alivePid = owner.pid;
  const deadOwner = spawn(process.execPath, ['-e', ''], { stdio: 'ignore' });
  const deadOwnerExited = new Promise((resolve) => deadOwner.on('exit', resolve));
  const deadPid = deadOwner.pid;
  await deadOwnerExited;

  let guardedPid = null;
  let orphanPid = null;
  try {
    guardedPid = await spawnOrphan(alivePid);
    orphanPid = await spawnOrphan(deadPid);
    assert.ok(await waitUntilReparented(guardedPid), '测试进程应被 reparent 到 init');
    assert.ok(await waitUntilReparented(orphanPid), '孤儿进程应被 reparent 到 init');

    const env = await readProcessEnv(orphanPid);
    assert.ok(env?.some((item) => item === `INLOE_GW_OWNER_PID=${deadPid}`), '应能读到 owner 环境标记');

    const first = await reapOrphanDshProcesses({ dshBin: sleeper });
    assert.ok(first.reaped.includes(orphanPid), 'owner 已死的孤儿应被回收');
    assert.ok(
      first.kept.some((item) => item.pid === guardedPid && item.reason === 'owner-alive'),
      'owner 存活时不应回收',
    );
    assert.ok(await waitFor(() => !isProcessAlive(orphanPid), 2000), '孤儿应已退出');
    assert.ok(isProcessAlive(guardedPid), 'owner 存活的进程应仍在');

    process.kill(alivePid, 'SIGKILL');
    await ownerExited;
    const second = await reapOrphanDshProcesses({ dshBin: sleeper });
    assert.ok(second.reaped.includes(guardedPid), 'owner 退出后应被回收');
    assert.ok(await waitFor(() => !isProcessAlive(guardedPid), 2000), '进程应已退出');
  } finally {
    killQuiet(guardedPid);
    killQuiet(orphanPid);
    killQuiet(alivePid);
  }
});

test('启动清扫 dryRun 只报告不杀', async () => {
  const deadOwner = spawn(process.execPath, ['-e', ''], { stdio: 'ignore' });
  const deadOwnerExited = new Promise((resolve) => deadOwner.on('exit', resolve));
  await deadOwnerExited;

  let orphanPid = null;
  try {
    orphanPid = await spawnOrphan(deadOwner.pid);
    assert.ok(await waitUntilReparented(orphanPid), '孤儿进程应被 reparent 到 init');

    const result = await reapOrphanDshProcesses({ dshBin: sleeper, dryRun: true });
    assert.ok(result.reaped.includes(orphanPid), 'dryRun 应报告孤儿');
    assert.ok(isProcessAlive(orphanPid), 'dryRun 不应真正杀进程');
  } finally {
    killQuiet(orphanPid);
  }
});

test('网关被 SIGKILL 后，DSH 子进程随看门狗一起回收（DshProcess 接线）', async () => {
  const fakeDsh = fixture('fake-dsh.mjs');
  const port = 20000 + Math.floor(Math.random() * 20000);
  const gateway = spawn(process.execPath, [fileURLToPath(new URL('../src/index.mjs', import.meta.url))], {
    cwd: fileURLToPath(new URL('..', import.meta.url)),
    stdio: ['ignore', 'pipe', 'pipe'],
    env: {
      ...process.env,
      PORT: String(port),
      INLOE_RUNTIME: 'dsh',
      DSH_BIN: fakeDsh,
      FAKE_DSH_MODE: 'hang',
      INLOE_STATE_STORE: 'memory',
      INLOE_RECOVER_ON_START: '0',
      INLOE_MODEL_SETTINGS: 'off',
      INLOE_STORAGE_ROOT: fileURLToPath(new URL('./.tmp-storage', import.meta.url)),
      INLOE_RESULT_ROOT: fileURLToPath(new URL('./.tmp-results', import.meta.url)),
    },
  });
  const gatewayExited = new Promise((resolve) => gateway.on('exit', resolve));
  let fakePid = null;
  try {
    const ready = await waitFor(async () => {
      try {
        await postJson(port, '/internal/agent/tasks', {});
        return true;
      } catch {
        return false;
      }
    }, 15000, 200);
    assert.equal(ready, true, '网关应完成启动');

    const created = await postJson(
      port,
      '/internal/agent/tasks',
      {
        tenantId: 'tenant_001',
        projectId: 'project_001',
        taskType: 'BID_DOCUMENT_ANALYSIS',
        agentProfile: 'bid-analysis',
        clientRequestId: `req-a1-${Date.now()}`,
        input: { fileIds: [], requirements: '只验证进程回收' },
        context: { approvalRequired: false },
      },
      { 'x-inloe-tenant': 'tenant_001' },
    );
    assert.equal(created.status, 202, `创建任务应成功：${created.text}`);

    fakePid = await (async () => {
      let found = null;
      await waitFor(async () => {
        const processes = await listProcesses();
        found = processes.find(
          (p) => p.ppid === gateway.pid && p.command.includes(fakeDsh) && p.command.includes('--profile sdk'),
        );
        return Boolean(found);
      }, 10000, 100);
      return found?.pid ?? null;
    })();
    assert.ok(fakePid, '网关应拉起 fake DSH 子进程');

    process.kill(gateway.pid, 'SIGKILL');
    await gatewayExited;
    const reaped = await waitFor(() => !isProcessAlive(fakePid), 6000);
    assert.equal(reaped, true, '网关被强杀后 DSH 子进程应被看门狗清杀');
  } finally {
    killQuiet(fakePid);
    killQuiet(gateway.pid);
  }
});
