/**
 * session/resume 探针：新进程启动后恢复已持久化会话，验证历史可读。
 * 用法：SESSION_ID=sess_xxx DSH_HOME=../dsh-runtime/.dsh-home node scripts/probe-resume.mjs
 */
import { spawn } from 'node:child_process';
import path from 'node:path';

const dshBin = process.env.DSH_BIN
  ?? path.resolve(process.cwd(), '../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js');
const dshHome = process.env.DSH_HOME
  ?? path.resolve(process.cwd(), '../dsh-runtime/.dsh-home');
const provider = process.env.DSH_PROVIDER ?? 'deepseek-official';
const model = process.env.DSH_MODEL ?? 'deepseek-flash';
const sessionId = process.env.SESSION_ID;
if (!sessionId) {
  console.error('SESSION_ID is required');
  process.exit(2);
}

const proc = spawn(process.execPath, [dshBin, '--profile', 'sdk'], {
  cwd: process.cwd(),
  env: { ...process.env, DSH_HOME: dshHome },
  stdio: ['pipe', 'pipe', 'pipe'],
});
let seq = 0;
const pending = new Map();
let buffer = '';
const events = [];
const assistantTexts = [];

function request(method, params, timeout = 20000) {
  const id = ++seq;
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(new Error(`JSON-RPC 超时：${method}`));
    }, timeout);
    pending.set(id, { resolve, reject, timer });
    proc.stdin.write(`${JSON.stringify({ jsonrpc: '2.0', id, method, params })}\n`);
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
    if (frame.id != null && pending.has(frame.id)) {
      const p = pending.get(frame.id);
      pending.delete(frame.id);
      clearTimeout(p.timer);
      if (frame.error) p.reject(new Error(frame.error.message));
      else p.resolve(frame.result);
      continue;
    }
    if (frame.method === 'session.event') {
      const evt = frame.params?.event ?? {};
      events.push(String(evt.type ?? ''));
      if (evt.type === 'assistant/message') {
        const text = (evt.data?.message?.content ?? [])
          .filter((c) => c.type === 'text' && c.text)
          .map((c) => c.text)
          .join('\n')
          .trim();
        if (text) assistantTexts.push(text);
      }
    }
  }
});
proc.stderr.setEncoding('utf8');
proc.stderr.on('data', (d) => process.stderr.write(`[dsh] ${d}`));

try {
  await request('initialize', {
    cwd: process.cwd(),
    provider,
    model,
    approvalRequests: true,
    clientInfo: { name: 'inloe-probe-resume', version: '0.1.0' },
    capabilities: {},
  });
  const resumed = await request('session/resume', { sessionId }, 30000);
  const recallPrompt = process.env.RESUME_PROBE_PROMPT;
  if (recallPrompt) {
    await request('session/prompt', {
      sessionId,
      contentBlocks: [{ type: 'text', text: recallPrompt }],
    }, 30000);
    await request('session/wait', { sessionId }, 120000);
  }
  console.log(JSON.stringify({
    ok: true,
    sessionId,
    resumeResult: resumed ?? null,
    replayedEvents: events.slice(0, 20),
    assistantTexts,
  }, null, 2));
} catch (err) {
  console.error(JSON.stringify({ ok: false, sessionId, error: err.message }, null, 2));
  process.exitCode = 2;
} finally {
  proc.kill('SIGTERM');
}
