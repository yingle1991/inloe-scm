/**
 * 测试用假 DSH 进程（stdio JSON-RPC）
 * 模式（--mode= 或 FAKE_DSH_MODE）：
 *  - ok：握手/prompt/等待正常，prompt 后回一条 assistant 文本并结束轮次
 *  - hang：握手/prompt 正常，150ms 后发 turn/start，session/wait 永不返回
 *  - no-init：initialize 不应答，用于启动超时
 *  - slow-init：500ms 后才应答 initialize
 *  - exit-on-prompt：prompt 时直接退出，用于异常退出
 *  - approval：prompt 后向客户端发 approval/request，收到应答后结束轮次
 *  - transient-once：第一轮以模型服务临时不可用结束，续跑的下一轮正常完成
 *  - truncated-once：第一轮以结果 JSON 截断（tool 参数不完整）结束，重新提交后正常完成
 *  - thinking：单轮带 reasoning 流与完整文本，用于思考过程采集
 *  - socket-primary-fallback：initialize 主服务商时首轮以 UND_ERR_SOCKET 断开，备用服务商成功（支持 --mode=socket-primary-fallback-resume-fail 模拟恢复失败）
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
let promptCount = 0;
let initializedProvider = null;
let initializedModel = null;
const failingProvider = process.env.FAKE_DSH_FAIL_PROVIDER ?? 'primary-route';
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
      initializedProvider = frame.params?.provider ?? null;
      initializedModel = frame.params?.model ?? null;
      log('initialize', { provider: initializedProvider, model: initializedModel });
      if (mode === 'no-init') continue;
      if (mode.endsWith('-backup-init-fail') && initializedProvider !== failingProvider) {
        send({ jsonrpc: '2.0', id: frame.id, error: { code: -32000, message: 'fake backup initialize failed' } });
        continue;
      }
      if (mode === 'slow-init') {
        setTimeout(() => reply(frame.id), 500);
        continue;
      }
      reply(frame.id);
      continue;
    }

    if (frame.method === 'session/resume') {
      log('resume', { sessionId, provider: initializedProvider, model: initializedModel });
      if (mode.endsWith('-resume-fail')) {
        send({ jsonrpc: '2.0', id: frame.id, error: { code: -32000, message: 'fake session resume failed' } });
        continue;
      }
      currentSessionId = sessionId;
      reply(frame.id, {});
      continue;
    }

    if (frame.method === 'session/prompt') {
      log('prompt', { sessionId, provider: initializedProvider, model: initializedModel });
      if (mode === 'exit-on-prompt') {
        process.exit(3);
      }
      reply(frame.id);
      if (mode === 'hang') {
        setTimeout(() => emitEvent(sessionId, 'turn/start'), 150);
      } else if (mode.startsWith('socket-primary-fallback')) {
        if (initializedProvider === failingProvider) {
          emitEvent(sessionId, 'turn/end', {
            reason: {
              kind: 'error',
              error: {
                code: 'PI_AI_ERROR',
                message: 'Connection error.: terminated: other side closed (UND_ERR_SOCKET)',
              },
            },
          });
        } else {
          emitEvent(sessionId, 'assistant/message', {
            message: { content: [{ type: 'text', text: `fake backup result ${sessionId}` }] },
          });
          emitEvent(sessionId, 'turn/end', { reason: { kind: 'completed', error: null } });
          if (pendingWaitId != null) {
            reply(pendingWaitId);
            pendingWaitId = null;
          }
        }
      } else if (mode === 'transient-once' && promptCount++ === 0) {
        emitEvent(sessionId, 'turn/end', {
          reason: {
            kind: 'error',
            error: {
              code: 'PI_AI_ERROR',
              message:
                'Service temporarily unavailable. Please check your API key or contact support. Model: deepseek-v4-flash-0731.',
            },
          },
        });
      } else if (mode === 'truncated-once' && promptCount++ === 0) {
        emitEvent(sessionId, 'turn/end', {
          reason: {
            kind: 'error',
            error: {
              code: 'MALFORMED_RESPONSE',
              message:
                'Tool call "inloe_result_submit": Unexpected end of JSON input at position 20845 (line 1 column 20846)',
            },
          },
        });
      } else if (mode === 'salvage-once') {
        // 第二个 keyTerm 缺对象闭合 }，报错自带完整参数原文，应被网关修复后采用
        const args =
          `{"taskId":"${sessionId}","result":{"status":"succeeded","summary":"s","keyTerms":`
          + '[{"term":"a","value":"1","evidence":{"section":"s1","page":"","quote":"q1"},'
          + '{"term":"b","value":"2","evidence":{"section":"s2","page":"","quote":"q2"}}],"risks":[]}}';
        emitEvent(sessionId, 'turn/end', {
          reason: {
            kind: 'error',
            error: {
              code: 'MALFORMED_RESPONSE',
              message:
                'Tool call "inloe_result_submit": Expected double-quoted property name in JSON at position 120\nReceived arguments:\n'
                + args,
            },
          },
        });
      } else if (mode === 'thinking') {
        okTurnPending = true;
        emitEvent(sessionId, 'turn/start', { turn: 1 });
        emitEvent(sessionId, 'assistant/message', {
          turn: 1,
          step: 1,
          message: {
            content: [
              { type: 'reasoning', text: '先通读资格条件，再整理评分办法。' },
              { type: 'text', text: `fake result ${sessionId}` },
            ],
          },
          stream: [
            {
              type: 'reasoning-chunks',
              index: 0,
              time0: Date.now(),
              dt: [120, 80],
              texts: ['先通读资格条件，', '再整理评分办法。'],
            },
            {
              type: 'text-chunks',
              index: 1,
              time0: Date.now(),
              dt: [10],
              texts: [`fake result ${sessionId}`],
            },
          ],
        });
        emitEvent(sessionId, 'turn/end', { turn: 1, reason: { kind: 'completed', error: null } });
        okTurnPending = false;
        if (pendingWaitId != null) {
          reply(pendingWaitId);
          pendingWaitId = null;
        }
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
