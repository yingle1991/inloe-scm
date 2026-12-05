/**
 * DshRuntime：真实 DSH SDK 运行时适配（stdio + 换行分隔 JSON-RPC）
 *
 * 已实测事实（@deepseek-ai/dsh 0.2.2-rc.5）：
 *  - `dsh --profile sdk --help` → "Serve DeepSeek Harness SDK clients over stdio JSON-RPC"
 *  - provider 只接受 `deepseek-official`；写别的值直接 -32603 "no adapter registered for provider"
 *  - 客户端方法：initialize / session/prompt / session/query / session/resume / session/wait / shutdown
 *  - 服务端通知：session.event、session.status、subagent.started、subagent.finished
 *  - 服务端请求：approval/request（需客户端应答 allowed-once / rejected / cancelled）
 *  - initialize 传 approvalRequests: true 才会把审批转给客户端
 *  - 无凭据时模型发现返回空目录不报错；有凭据但无效时 stderr 打 401
 */
import { spawn } from 'node:child_process';
import path from 'node:path';
import plugin from '../../../plugins/inloe-demo-plugin/src/index.mjs';
import { LIMITS, readScopedBuffer, tryReadScopedJson } from '../../../plugins/inloe-demo-plugin/src/sandbox.mjs';
import { PROMPT_VERSION, buildBidReviewPrompt } from '../prompts/bid-review.mjs';

// DSH 会话事件 → INLOE 业务事件
const EVENT_MAP = {
  'turn/start': 'AGENT_STEP_STARTED',
  'turn/end': 'AGENT_STEP_ENDED',
  'agent/inbox/spliced': null,
  'permission/preset': null,
  'sandbox/mode': null,
  'approval/policy': null,
};

export class DshRuntime {
  constructor({ dshBin, dshHome, cwd, provider, model, resultRoot, startupWaitMs = 8000 } = {}) {
    this.name = 'dsh';
    this.dshBin = dshBin ?? path.resolve(process.cwd(), '../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js');
    this.dshHome = dshHome ?? path.resolve(process.cwd(), '../dsh-runtime/.dsh-home');
    this.cwd = cwd ?? process.cwd();
    this.resultRoot = resultRoot ?? process.env.INLOE_RESULT_ROOT ?? path.resolve(process.cwd(), 'data/results');
    this.storageRoot = process.env.INLOE_STORAGE_ROOT ?? path.resolve(process.cwd(), 'data/files');
    // 实测：provider 必须是 deepseek-official；model 取内置目录 deepseek-flash / deepseek-v4-pro
    this.provider = provider ?? 'deepseek-official';
    this.model = model ?? 'deepseek-flash';
    this.startupWaitMs = startupWaitMs;
    this.proc = null;
    this.pending = new Map();
    this.seq = 0;
    this.sessions = new Map();
    this.sessionWaits = new Map();
    this.turnErrors = new Map();
    this.lastAssistantText = new Map();
    this.currentSessionId = null;
    // 超时/取消/完成后的会话不再接收 DSH 迟到帧，避免污染其他任务或已终结任务
    this.closedSessions = new Set();
    // 当前仍在执行的会话；为空时可在中止后终止进程，真正停掉模型轮次
    this.activeSessions = new Set();
    this.abortReap = process.env.INLOE_DSH_ABORT_REAP ?? 'idle';
    this.reaping = false;
    this.exitPromise = null;
    this.resolveExit = null;
  }

  async invokeTool(name, args, ctx) {
    // 真实模式下工具由 DSH 插件树调用；此处保留同名实现用于自检与 mock 对齐
    return plugin.invoke(name, args, ctx);
  }

  #write(frame) {
    if (!this.proc?.stdin.writable) throw new Error('DSH 进程未就绪');
    this.proc.stdin.write(`${JSON.stringify(frame)}\n`);
  }

  #safeWrite(frame) {
    try {
      this.#write(frame);
    } catch {
      /* DSH 已退出：调用方已有兜底，不因回写失败再抛 */
    }
  }

  #request(method, params, timeoutMs = 15000) {
    const id = ++this.seq;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(Object.assign(new Error(`JSON-RPC 超时：${method}`), { code: 'GW_INIT_TIMEOUT' }));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer, method });
      this.#write({ jsonrpc: '2.0', id, method, params });
    });
  }

  // session/wait 可按会话单独取消（任务超时/取消），不影响同进程其他任务
  #waitForSession(sessionId, timeoutMs) {
    const id = ++this.seq;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        this.sessionWaits.delete(sessionId);
        reject(Object.assign(new Error(`会话等待超时：${sessionId}`), { code: 'GW_TURN_WAIT_TIMEOUT' }));
      }, timeoutMs);
      const entry = { id, resolve, reject, timer, method: 'session/wait', sessionId };
      this.pending.set(id, entry);
      this.sessionWaits.set(sessionId, entry);
      this.#write({ jsonrpc: '2.0', id, method: 'session/wait', params: { sessionId } });
    });
  }

  async boot(ctx) {
    if (this.reaping && this.exitPromise) await this.exitPromise;
    if (this.proc) return this.proc;
    const proc = spawn(process.execPath, [this.dshBin, '--profile', 'sdk'], {
      cwd: this.cwd,
      env: { ...process.env, DSH_HOME: this.dshHome },
      stdio: ['pipe', 'pipe', 'pipe'],
    });
    this.proc = proc;

    let buffer = '';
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
          continue; // 非 JSON 帧丢弃，避免污染协议通道
        }
        this.#dispatch(frame, ctx);
      }
    });
    proc.stderr.setEncoding('utf8');
    proc.stderr.on('data', (d) => {
      const text = String(d).trim();
      if (text) process.stderr.write(`[dsh] ${text}\n`);
    });
    proc.on('exit', (code) => {
      for (const [, p] of this.pending) {
        clearTimeout(p.timer);
        p.reject(Object.assign(new Error(`DSH 进程退出 code=${code}`), { code: 'GW_UPSTREAM_ERROR' }));
      }
      this.pending.clear();
      this.sessionWaits.clear();
      this.closedSessions.clear();
      if (this.proc === proc) this.proc = null;
      this.reaping = false;
      this.resolveExit?.();
      this.resolveExit = null;
      this.exitPromise = null;
    });

    await this.#request('initialize', {
      cwd: this.cwd,
      provider: this.provider,
      model: this.model,
      approvalRequests: true, // 不开则不把审批转给客户端，高风险工具会被直接拒绝
      clientInfo: { name: 'inloe-gateway', version: '0.1.0' },
      capabilities: {},
    }, this.startupWaitMs);
    return this.proc;
  }

  #dispatch(frame, ctx) {
    // 协议分发跑在 socket data 回调里：任何单帧异常都不能击穿整个网关进程
    try {
      this.#handleFrame(frame, ctx);
    } catch (err) {
      process.stderr.write(`[dsh:dispatch] 丢弃异常帧 ${frame?.method ?? frame?.id}: ${err.message}\n`);
    }
  }

  #handleFrame(frame, ctx) {
    // 多任务共用一个 DSH 进程：审批与事件按 sessionId 路由到各自任务上下文
    const sessionCtx = (sessionId) => {
      const taskId = String(sessionId ?? '').replace(/^sess_/, '');
      return this.sessions.get(taskId) ?? ctx;
    };
    // 1) 对本文请求的响应
    if (frame.id != null && this.pending.has(frame.id)) {
      const p = this.pending.get(frame.id);
      this.pending.delete(frame.id);
      clearTimeout(p.timer);
      if (p.sessionId) this.sessionWaits.delete(p.sessionId);
      if (frame.error) {
        p.reject(Object.assign(new Error(frame.error.message), { code: 'GW_UPSTREAM_ERROR', rpcCode: frame.error.code }));
      } else {
        p.resolve(frame.result);
      }
      return;
    }

    // 2) 服务端发来的请求：审批必须应答，否则该工具调用被判 unavailable
    if (frame.id != null && frame.method === 'approval/request') {
      if (this.closedSessions.has(frame.params?.sessionId)) {
        // 任务已超时/取消/完成：迟到审批直接应答 cancelled
        this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome: 'cancelled' } });
        return;
      }
      const target = sessionCtx(frame.params?.sessionId);
      const reason = frame.params?.reason ?? frame.params?.description ?? '';
      const tool = frame.params?.toolName ?? frame.params?.tool ?? 'unknown';
      let approval;
      try {
        approval = target.awaitApproval({ tool, level: 'T3', reason });
      } catch {
        // 任务已是终态（超时/取消）：应答 cancelled，避免 DSH 侧悬挂
        this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome: 'cancelled' } });
        return;
      }
      const { approvalId, promise } = approval;
      promise.then((verdict) => {
        const outcome = verdict.decision === 'approve' ? 'allowed-once' : 'rejected';
        this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome } });
        target.emit('AGENT_STEP_ENDED', { step: 'approval', ok: outcome === 'allowed-once', approvalId });
      }).catch(() => {
        this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome: 'cancelled' } });
      });
      return;
    }

    // 3) 服务端通知：会话事件与状态
    if (frame.method === 'session.event') {
      const evt = frame.params?.event ?? {};
      const sid = frame.params?.sessionId ?? this.currentSessionId;
      if (this.closedSessions.has(sid)) return;
      const target = sessionCtx(sid);
      if (process.env.DSH_DEBUG_EVENTS === '1') {
        process.stderr.write(`[dsh:event] ${evt.type} ${JSON.stringify(evt.data ?? null).slice(0, 600)}\n`);
      }
      if (evt.type === 'assistant/message') {
        const text = (evt.data?.message?.content ?? [])
          .filter((c) => c.type === 'text' && c.text)
          .map((c) => c.text)
          .join('\n')
          .trim();
        if (text) this.lastAssistantText.set(sid, text);
      }
      if (evt.type === 'turn/end' && evt.data?.reason?.kind === 'error') {
        this.turnErrors.set(sid, evt.data.reason.error?.message ?? 'DSH 轮次异常结束');
      }
      const mapped = EVENT_MAP[evt.type];
      if (mapped) target.emit(mapped, { dshType: evt.type, seq: evt.seq, data: evt.data ?? null });
      return;
    }
    if (frame.method === 'session.status') {
      if (this.closedSessions.has(frame.params?.sessionId)) return;
      sessionCtx(frame.params?.sessionId).emit('AGENT_STEP_STARTED', { step: 'session.status', status: frame.params?.status });
      return;
    }
    if (frame.method === 'subagent.started' || frame.method === 'subagent.finished') {
      if (this.closedSessions.has(frame.params?.sessionId)) return;
      sessionCtx(frame.params?.sessionId).emit('AGENT_STEP_STARTED', { step: frame.method, subagent: frame.params?.id ?? null });
    }
  }

  async start(ctx) {
    await this.boot(ctx);
    // 会话 id 由 INLOE 生成并复用：同一任务重试不会新建会话（DSH 会拒绝重复创建）
    const sessionId = `sess_${ctx.task.taskId}`;
    this.currentSessionId = sessionId;
    this.closedSessions.delete(sessionId);
    this.activeSessions.add(sessionId);
    this.sessions.set(ctx.task.taskId, ctx);
    ctx.onSessionStart?.(sessionId);
    try {
      await this.#request('session/prompt', {
        sessionId,
        contentBlocks: [
          {
            type: 'text',
            text: await this.#buildPrompt(ctx.task),
          },
        ],
      }, 30000);
      if (this.closedSessions.has(sessionId)) {
        throw Object.assign(new Error(`会话已中止：${sessionId}`), { code: 'GW_TASK_CANCELLED' });
      }

      // 等待本轮结束；期间事件由 session.event 通知实时推送。
      // 等待上限与任务截止时间对齐，避免本地等待先于任务超时误判。
      const deadline = ctx.task.timeoutAt ? Date.parse(ctx.task.timeoutAt) : NaN;
      const waitMs = Number.isFinite(deadline) ? Math.max(1000, deadline - Date.now()) : 120000;
      const settled = await this.#waitForSession(sessionId, waitMs).catch((err) => ({ error: err.message, code: err.code }));
      if (settled?.error) {
        const code = ['GW_TASK_TIMEOUT', 'GW_TASK_CANCELLED'].includes(settled.code)
          ? settled.code
          : settled.code === 'GW_TURN_WAIT_TIMEOUT'
            ? 'GW_TASK_TIMEOUT'
            : 'GW_TURN_WAIT_FAILED';
        throw Object.assign(new Error(settled.error), { code });
      }

      const turnError = this.turnErrors.get(sessionId);
      if (turnError) throw Object.assign(new Error(turnError), { code: 'DSH_TURN_FAILED' });

      // 真实轮次中结果由 inloe_result_submit 工具落盘，网关在轮次结束后读回；
      // 插件树尚未挂载时，退回使用模型最后一条文本回答，避免真实轮次白跑
      let result = await this.#loadResult(ctx.task.taskId);
      if (!result) {
        const text = this.lastAssistantText.get(sessionId);
        if (text) {
          result = {
            taskId: ctx.task.taskId,
            agentProfile: ctx.task.agentProfile,
            status: 'succeeded',
            summary: text,
            clauses: [],
            generatedBy: { runtime: 'dsh', model: this.model, source: 'assistant-text' },
          };
        }
      }
      if (!result) {
        throw Object.assign(
          new Error(`DSH 轮次已结束但未提交结果（${path.join(this.resultRoot, `${ctx.task.taskId}.json`)} 不存在）`),
          { code: 'GW_RESULT_NOT_SUBMITTED' },
        );
      }
      result.promptVersion = result.promptVersion ?? PROMPT_VERSION;
      ctx.setResult(result);
      return { sessionId };
    } catch (err) {
      // ERROR_RAISED 由 server.runTask 统一上报，避免同一失败重复发事件
      throw Object.assign(err, { code: err.code ?? 'GW_UPSTREAM_ERROR' });
    } finally {
      this.activeSessions.delete(sessionId);
      this.closedSessions.add(sessionId);
      this.sessions.delete(ctx.task.taskId);
      this.lastAssistantText.delete(sessionId);
      this.turnErrors.delete(sessionId);
    }
  }

  async #buildPrompt(task) {
    const requirements = task.input?.requirements ?? '解析招标文件并识别资格条件与评分标准';
    const fileId = task.input?.fileIds?.[0];
    let docText = '';
    if (fileId) {
      try {
        const { buffer } = await readScopedBuffer(this.storageRoot, fileId, { maxBytes: LIMITS.maxDocumentBytes });
        docText = buffer.toString('utf8');
      } catch (err) {
        process.stderr.write(`[gateway] 文件读取被沙箱拒绝 fileId=${fileId} code=${err.code ?? 'UNKNOWN'}\n`);
      }
    }
    return buildBidReviewPrompt({ task, fileId, docText, requirements });
  }

  async #loadResult(taskId) {
    try {
      return await tryReadScopedJson(this.resultRoot, `${path.basename(taskId)}.json`, {
        maxBytes: LIMITS.maxResultBytes,
      });
    } catch (err) {
      process.stderr.write(`[gateway] 结果读取被沙箱拒绝 taskId=${taskId} code=${err.code ?? 'UNKNOWN'}\n`);
      return null;
    }
  }

  // 指定 sessionId 时只中止该会话的等待并丢弃其迟到帧；不传参为探针/停机路径，整进程退出。
  // DSH 无 session/cancel：若进程内已无其他活跃会话，终止进程才能真正停掉模型轮次（可计费）。
  cancel(sessionId, reason = 'cancelled') {
    if (!sessionId) {
      if (this.proc) this.proc.kill('SIGTERM');
      this.proc = null;
      return;
    }
    this.closedSessions.add(sessionId);
    this.activeSessions.delete(sessionId);
    const taskId = String(sessionId).replace(/^sess_/, '');
    this.sessions.delete(taskId);
    this.lastAssistantText.delete(sessionId);
    this.turnErrors.delete(sessionId);

    const wait = this.sessionWaits.get(sessionId);
    if (wait) {
      this.sessionWaits.delete(sessionId);
      this.pending.delete(wait.id);
      clearTimeout(wait.timer);
      wait.reject(
        Object.assign(new Error(`会话已中止：${sessionId}`), {
          code: reason === 'timeout' ? 'GW_TASK_TIMEOUT' : 'GW_TASK_CANCELLED',
        }),
      );
    }
    if (this.abortReap !== 'never' && this.activeSessions.size === 0) this.#reapIdle(reason);
  }

  #reapIdle(reason) {
    if (!this.proc || this.reaping) return;
    const proc = this.proc;
    if (proc.exitCode !== null) {
      this.proc = null;
      return;
    }
    this.reaping = true;
    this.exitPromise = new Promise((resolve) => {
      this.resolveExit = resolve;
    });
    process.stderr.write(`[dsh] 无活跃会话，终止进程以停止模型轮次（${reason}）\n`);
    proc.kill('SIGTERM');
    const timer = setTimeout(() => {
      if (proc.exitCode === null) proc.kill('SIGKILL');
    }, 3000);
    timer.unref?.();
  }
}

/** 独立握手探针：只验证 initialize 是否被接受，不发起模型调用 */
export async function probeHandshake(opts = {}) {
  const runtime = new DshRuntime(opts);
  try {
    await runtime.boot({ emit() {}, awaitApproval() { throw new Error('probe 不处理审批'); } });
    return { ok: true, provider: runtime.provider, model: runtime.model };
  } catch (err) {
    return { ok: false, code: err.code ?? 'UNKNOWN', message: err.message };
  } finally {
    runtime.cancel();
  }
}

export default DshRuntime;