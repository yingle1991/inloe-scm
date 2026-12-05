/**
 * 测试用假 DSH 进程（stdio JSON-RPC）
 * 模式（--mode= 或 FAKE_DSH_MODE）：
 *  - ok：握手/prompt/等待正常，prompt 后回一条 assistant 文本并结束轮次
 *  - hang：握手/prompt 正常，150ms 后发 turn/start，session/wait 永不返回
 *  - no-init：initialize 不应答，用于启动超时
 *  - slow-init：500ms 后才应答 initialize
 *  - exit-on-prompt：prompt 时直接退出，用于异常退出
 *  - approval：prompt 后向客户端发 approval/request，收到应答后结束轮次
 * 进程生命周期写入 FAKE_DSH_LOG（JSON Lines），供测试统计并发与回收。
 */
import { appendFileSync } from 'node:fs';

const modeArg = process.argv.find((a) => a.startsWith('--mode='));
const mode = modeArg ? modeArg.slice('--mode='.length) : (process.env.FAKE_DSH_MODE ?? 'ok');
const logPath = process.env.FAKE_DSH_LOG;
// ok/approval 模式下模拟真实执行耗时，供压测与取消时延观测
const workDelayMs = Math.max(0, Number(process.env.FAKE_DSH_DELAY_MS ?? 0) || 0);

function log(event, extra = {}) {
  if (!logPath) return;
  try {
    appendFileSync(logPath, `${JSON.stringify({ event, pid: process.pid, at: Date.now(), ...extra })}\n`);
  } catch {
    /* 日志失败不影响协议行为 */
  }
}

function send(frame) {
  process.stdout.write(`${JSON.stringify(frame)}\n`);
}

function reply(id, result = {}) {
  send({ jsonrpc: '2.0', id, result });
}

function emitEvent(sessionId, type, data = {}) {
  send({ jsonrpc: '2.0', method: 'session.event', params: { sessionId, event: { type, data } } });
}

let buffer = '';
let exitLogged = false;
let approvalRequestId = null;
let approvalDone = false;
let pendingWaitId = null;
let currentSessionId = null;
let okTurnPending = false;
log('start', { mode });

function logExit(info) {
  if (exitLogged) return;
  exitLogged = true;
  log('exit', info);
}

// 显式处理信号：Node 默认被 SIGTERM 杀死时不会触发 exit 事件，测试需要可观测的回收记录
process.on('exit', (code) => logExit({ code }));
for (const signal of ['SIGTERM', 'SIGINT']) {
  process.on(signal, () => {
    logExit({ signal });
    process.exit(0);
  });
}

process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => {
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

    // 客户端对 approval/request 的应答：无 method，只有 id/result
    if (frame.id != null && frame.method == null && frame.id === approvalRequestId) {
      log('approval-result', { sessionId: currentSessionId, outcome: frame.result?.outcome ?? null });
      approvalDone = true;
      approvalRequestId = null;
      emitEvent(currentSessionId, 'assistant/message', {
        message: { content: [{ type: 'text', text: `fake result ${currentSessionId}` }] },
      });
      emitEvent(currentSessionId, 'turn/end', { reason: { kind: 'completed', error: null } });
      if (pendingWaitId != null) {
        reply(pendingWaitId);
        pendingWaitId = null;
      }
      continue;
    }

    if (frame.id == null || !frame.method) continue;
    const sessionId = frame.params?.sessionId ?? null;

    if (frame.method === 'initialize') {
      log('initialize');
      if (mode === 'no-init') continue;
      if (mode === 'slow-init') {
        setTimeout(() => reply(frame.id), 500);
        continue;
      }
      reply(frame.id);
      continue;
    }

    if (frame.method === 'session/prompt') {
      log('prompt', { sessionId });
      if (mode === 'exit-on-prompt') {
        process.exit(3);
      }
      reply(frame.id);
      if (mode === 'hang') {
        setTimeout(() => emitEvent(sessionId, 'turn/start'), 150);
      } else if (mode === 'approval') {
        currentSessionId = sessionId;
        approvalDone = false;
        approvalRequestId = 900000 + (process.pid % 1000);
        log('approval-request', { sessionId });
        send({
          jsonrpc: '2.0',
          id: approvalRequestId,
          method: 'approval/request',
          params: { sessionId, toolName: 'inloe_result_submit', reason: 'fake T3 approval' },
        });
      } else {
        okTurnPending = true;
        const finish = () => {
          okTurnPending = false;
          emitEvent(sessionId, 'assistant/message', {
            message: { content: [{ type: 'text', text: `fake result ${sessionId}` }] },
          });
          emitEvent(sessionId, 'turn/end', {
            reason: { kind: 'completed', error: null },
          });
          if (pendingWaitId != null) {
            reply(pendingWaitId);
            pendingWaitId = null;
          }
        };
        if (workDelayMs > 0) setTimeout(finish, workDelayMs);
        else finish();
      }
      continue;
    }

    if (frame.method === 'session/wait') {
      log('wait', { sessionId });
      if (mode === 'hang') continue;
      if (okTurnPending || (mode === 'approval' && !approvalDone)) {
        pendingWaitId = frame.id;
        continue;
      }
      reply(frame.id);
      continue;
    }

    if (frame.method === 'shutdown') {
      log('shutdown');
      reply(frame.id);
      setTimeout(() => process.exit(0), 5);
    }
  }
});
