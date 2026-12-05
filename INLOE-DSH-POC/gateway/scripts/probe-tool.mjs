/**
 * 插件树工具探针：真实 DSH 轮次中验证自定义工具可见、可调用、审批可达。
 * 用法：
 *   DSH_HOME=../dsh-runtime/.dsh-home INLOE_RESULT_ROOT=/tmp/inloe-results \
 *   PROBE_PROMPT="请调用 inloe_project_query 查询 project_001 并复述项目名称" \
 *   node scripts/probe-tool.mjs
 * 环境变量：
 *   DSH_BIN / DSH_HOME / DSH_PROVIDER / DSH_MODEL  同 probe-dsh.mjs
 *   PROBE_PROMPT      提示词，默认项目查询 + 结果回传两段式
 *   PROBE_TASK_ID     结果回传使用的任务 ID，默认 probe_<timestamp>
 *   PROBE_APPROVAL    审批应答，默认 allowed-once
 *   PROBE_TIMEOUT_MS  轮次等待上限，默认 180000
 */
import { spawn } from 'node:child_process';
import path from 'node:path';
import { rm } from 'node:fs/promises';
import { scopeRootDir, writeTaskScope } from '../../../plugins/inloe-demo-plugin/src/sandbox.mjs';

const dshBin = process.env.DSH_BIN
  ?? path.resolve(process.cwd(), '../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js');
const dshHome = process.env.DSH_HOME
  ?? path.resolve(process.cwd(), '../dsh-runtime/.dsh-home');
const provider = process.env.DSH_PROVIDER ?? 'deepseek-official';
const model = process.env.DSH_MODEL ?? 'deepseek-flash';
const taskId = process.env.PROBE_TASK_ID ?? `task_probe_${Date.now()}`;
const sessionId = `sess_${taskId}`;
const scopeRoot = scopeRootDir();
const probeFileId = process.env.PROBE_FILE_ID;
let probeScopeWritten = false;
const prompt = process.env.PROBE_PROMPT ?? [
  `请依次执行：1) 调用 inloe_project_query 查询 project_001 的项目名称；`,
  `2) 调用 inloe_result_submit 提交结果，taskId 为 ${taskId}，result 为 {"status":"succeeded","summary":"项目查询完成","clauses":[]}。`,
  '完成后用一句话总结。',
].join('\n');
const outcome = process.env.PROBE_APPROVAL ?? 'allowed-once';
const timeoutMs = Number(process.env.PROBE_TIMEOUT_MS ?? 180000);

// 探针模拟网关行为：先落任务 scope，再启动 DSH，确保工具围栏可验证
if (process.env.PROBE_SKIP_SCOPE !== '1') {
  await writeTaskScope(
    {
      version: 1,
      taskId,
      tenantId: 'tenant_001',
      projectId: 'project_001',
      fileIds: probeFileId ? [probeFileId] : [],
      approvalRequired: true,
      createdAt: new Date().toISOString(),
    },
    { scopeRoot },
  );
  probeScopeWritten = true;
}

const proc = spawn(process.execPath, [dshBin, '--profile', 'sdk'], {
  cwd: process.cwd(),
  env: { ...process.env, DSH_HOME: dshHome },
  stdio: ['pipe', 'pipe', 'pipe'],
});

let seq = 0;
const pending = new Map();
const toolEvents = [];
const assistantTexts = [];
let buffer = '';

function write(frame) {
  proc.stdin.write(`${JSON.stringify(frame)}\n`);
}

function request(method, params, timeout = 30000) {
  const id = ++seq;
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(new Error(`JSON-RPC 超时：${method}`));
    }, timeout);
    pending.set(id, { resolve, reject, timer });
    write({ jsonrpc: '2.0', id, method, params });
  });
}

proc.stdout.setEncoding('utf8');
proc.stdout.on('data', (chunk) => {
  buffer += chunk;
  let idx;
  while ((idx = buffer.indexOf('\n')) >= 0) {
    const line = buffer.slice(0, idx).trim();
    buffer = buffer.slice(idx + 1);
    if (!line) continue;
    let frame;
    try {
      frame = JSON.parse(line);
    } catch {
      continue;
    }
    dispatch(frame);
  }
});
proc.stderr.setEncoding('utf8');
proc.stderr.on('data', (d) => process.stderr.write(`[dsh] ${d}`));

function dispatch(frame) {
  if (frame.id != null && pending.has(frame.id)) {
    const p = pending.get(frame.id);
    pending.delete(frame.id);
    clearTimeout(p.timer);
    if (frame.error) p.reject(new Error(frame.error.message));
    else p.resolve(frame.result);
    return;
  }
  if (frame.id != null && frame.method === 'approval/request') {
    const tool = frame.params?.toolName ?? frame.params?.tool ?? 'unknown';
    const reason = frame.params?.reason ?? '';
    console.log(`[approval] ${tool} → ${outcome}（${reason}）`);
    toolEvents.push({ type: 'approval/request', tool, reason, outcome });
    write({ jsonrpc: '2.0', id: frame.id, result: { outcome } });
    return;
  }
  if (frame.method === 'session.event') {
    const evt = frame.params?.event ?? {};
    const type = String(evt.type ?? '');
    if (type.startsWith('tool/') || type.includes('tool')) {
      toolEvents.push({ type, data: evt.data ?? null });
      console.log(`[event] ${type} ${JSON.stringify(evt.data ?? null).slice(0, 300)}`);
    }
    if (type === 'assistant/message') {
      const text = (evt.data?.message?.content ?? [])
        .filter((c) => c.type === 'text' && c.text)
        .map((c) => c.text)
        .join('\n')
        .trim();
      if (text) assistantTexts.push(text);
    }
  }
}

function fail(err) {
  console.error(`probe-tool failed: ${err.message}`);
  proc.kill('SIGTERM');
  process.exit(2);
}

try {
  await request('initialize', {
    cwd: process.cwd(),
    provider,
    model,
    approvalRequests: true,
    clientInfo: { name: 'inloe-probe-tool', version: '0.1.0' },
    capabilities: {},
  }, 20000);

  await request('session/prompt', {
    sessionId,
    contentBlocks: [{ type: 'text', text: prompt }],
  }, 30000);

  await request('session/wait', { sessionId }, timeoutMs);
  const keyEvents = toolEvents.map((e) => e.type);
  console.log(JSON.stringify({
    ok: true,
    sessionId,
    taskId,
    assistantTexts,
    toolEvents: keyEvents,
    calledInloeTools: keyEvents.length > 0,
  }, null, 2));
} catch (err) {
  fail(err);
} finally {
  proc.kill('SIGTERM');
  if (probeScopeWritten) await rm(path.join(scopeRoot, `${taskId}.json`), { force: true }).catch(() => {});
}
