/**
 * 单任务 DSH 子进程（stdio + 换行分隔 JSON-RPC）
 *
 * 一个实例只服务一个任务、一个会话：不再按 sessionId 在共享进程内路由审批与事件，
 * 进程退出即该任务结束，迟到帧随 closed 标记丢弃。
 *
 * 已实测事实（@deepseek-ai/dsh 0.2.2-rc.5）：
 *  - 客户端方法：initialize / session/prompt / session/query / session/resume / session/wait / shutdown
 *  - 服务端通知：session.event、session.status、subagent.started、subagent.finished
 *  - 服务端请求：approval/request（应答 allowed-once / rejected / cancelled）
 *  - provider 只接受 deepseek-official
 */
import { spawn } from 'node:child_process';

const EVENT_MAP = {
  'turn/start': 'AGENT_STEP_STARTED',
  'turn/end': 'AGENT_STEP_ENDED',
  'agent/inbox/spliced': null,
  'permission/preset': null,
  'sandbox/mode': null,
  'approval/policy': null,
};

const TOOL_LEVELS = {
  inloe_project_query: 'T1',
  inloe_document_parse: 'T1',
  inloe_result_submit: 'T3',
};

const TERM_GRACE_MS = 3000;

function toolLevel(name) {
  return TOOL_LEVELS[name] ?? 'T2';
}

function cancelCode(reason) {
  return reason === 'timeout' ? 'GW_TASK_TIMEOUT' : 'GW_TASK_CANCELLED';
}

export class DshProcess {
  constructor({
    dshBin,
    dshHome,
    cwd,
    provider,
    model,
    startupTimeoutMs = 8000,
    ctx = null,
    forwardStderr = true,
  } = {}) {
    this.dshBin = dshBin;
    this.dshHome = dshHome;
    this.cwd = cwd ?? process.cwd();
    this.provider = provider ?? 'deepseek-official';
    this.model = model ?? 'deepseek-flash';
    this.startupTimeoutMs = startupTimeoutMs;
    this.ctx = ctx;
    this.forwardStderr = forwardStderr;

    this.proc = null;
    this.pending = new Map();
    this.seq = 0;
    this.sessionId = null;
    this.waitEntry = null;
    this.closed = false;
    this.spawnError = null;
    this.lastAssistantText = null;
    this.turnError = null;
    this.toolStarts = new Map();
    this.exited = null;
    this.exitInfo = null;
    this.resolveExit = null;
    this.terminating = false;
    this.aborted = false;
    this.cancelRequestedAt = null;
    this.processExitedAt = null;
  }

  get pid() {
    return this.proc?.pid ?? null;
  }

  get timings() {
    return {
      pid: this.pid,
      cancelRequestedAt: this.cancelRequestedAt,
      processExitedAt: this.processExitedAt,
      exitCode: this.exitInfo ? this.exitInfo.code : null,
      signal: this.exitInfo ? this.exitInfo.signal : null,
      reason: this.terminating || null,
    };
  }

  get exitCode() {
    return this.exitInfo ? this.exitInfo.code : null;
  }

  spawn() {
    if (this.proc) return this.proc;
    const proc = spawn(process.execPath, [this.dshBin, '--profile', 'sdk'], {
      cwd: this.cwd,
      env: { ...process.env, DSH_HOME: this.dshHome },
      stdio: ['pipe', 'pipe', 'pipe'],
    });
    this.proc = proc;
    this.exited = new Promise((resolve) => {
      this.resolveExit = resolve;
    });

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
        this.#dispatch(frame);
      }
    });

    proc.stderr.setEncoding('utf8');
    proc.stderr.on('data', (d) => {
      if (!this.forwardStderr) return;
      const text = String(d).trim();
      if (text) process.stderr.write(`[dsh] ${text}\n`);
    });

    proc.on('error', (err) => {
      this.spawnError = Object.assign(new Error(`DSH 进程启动失败：${err.message}`), { code: 'GW_DSH_SPAWN_FAILED' });
      this.#rejectPending(this.spawnError);
    });

    proc.on('exit', (code, signal) => {
      this.exitInfo = { code, signal };
      this.processExitedAt = new Date().toISOString();
      const err = Object.assign(new Error(`DSH 进程退出 code=${code} signal=${signal ?? 'none'}`), {
        code: this.closed ? cancelCode(this.terminating || 'cancelled') : 'GW_DSH_PROCESS_EXITED',
      });
      this.#rejectPending(err);
      this.waitEntry = null;
      this.resolveExit?.();
      this.resolveExit = null;
    });

    // 取到槽位后、进程拉起前就被取消：立即终止，避免留下无用子进程
    if (this.closed) this.#terminate();
    return proc;
  }

  async initialize() {
    if (this.closed) {
      throw Object.assign(new Error(`会话已中止：${this.sessionId ?? 'unknown'}`), {
        code: cancelCode(this.terminating || 'cancelled'),
      });
    }
    this.spawn();
    if (this.spawnError) throw this.spawnError;
    try {
      const result = await this.#request(
        'initialize',
        {
          cwd: this.cwd,
          provider: this.provider,
          model: this.model,
          approvalRequests: true,
          clientInfo: { name: 'inloe-gateway', version: '0.1.0' },
          capabilities: {},
        },
        this.startupTimeoutMs,
      );
      return result;
    } catch (err) {
      if (err.code === 'GW_REQUEST_TIMEOUT') {
        throw Object.assign(new Error(`DSH 启动握手超时（${this.startupTimeoutMs}ms）`), { code: 'GW_DSH_STARTUP_TIMEOUT' });
      }
      if (err.code === 'GW_DSH_SPAWN_FAILED' || err.code === 'GW_DSH_PROCESS_EXITED') throw err;
      if (err.rpcCode != null) {
        throw Object.assign(new Error(`DSH 握手被拒绝：${err.message}`), { code: 'GW_DSH_HANDSHAKE_FAILED', rpcCode: err.rpcCode });
      }
      throw err;
    }
  }

  beginSession(sessionId) {
    if (this.sessionId && this.sessionId !== sessionId) {
      throw Object.assign(new Error(`DSH 进程已绑定会话 ${this.sessionId}`), { code: 'GW_DSH_PROCESS_BUSY' });
    }
    this.sessionId = sessionId;
    this.closed = false;
    return sessionId;
  }

  #write(frame) {
    if (!this.proc?.stdin.writable) {
      throw Object.assign(new Error('DSH 进程未就绪'), { code: 'GW_DSH_PROCESS_EXITED' });
    }
    this.proc.stdin.write(`${JSON.stringify(frame)}\n`);
  }

  #safeWrite(frame) {
    try {
      this.#write(frame);
    } catch {
      /* 进程已退出：调用方已有兜底，不因回写失败再抛 */
    }
  }

  #request(method, params, timeoutMs = 15000) {
    const id = ++this.seq;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(Object.assign(new Error(`JSON-RPC 超时：${method}`), { code: 'GW_REQUEST_TIMEOUT' }));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer, method });
      try {
        this.#write({ jsonrpc: '2.0', id, method, params });
      } catch (err) {
        clearTimeout(timer);
        this.pending.delete(id);
        reject(err);
      }
    });
  }

  async prompt(text, timeoutMs = 30000) {
    if (this.closed) throw Object.assign(new Error(`会话已中止：${this.sessionId}`), { code: cancelCode(this.terminating) });
    return this.#request('session/prompt', {
      sessionId: this.sessionId,
      contentBlocks: [{ type: 'text', text }],
    }, timeoutMs);
  }

  waitForSession(timeoutMs) {
    if (!this.sessionId) return Promise.reject(Object.assign(new Error('会话未建立'), { code: 'GW_SESSION_NOT_FOUND' }));
    if (this.closed) return Promise.reject(Object.assign(new Error(`会话已中止：${this.sessionId}`), { code: cancelCode(this.terminating) }));
    const id = ++this.seq;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        this.waitEntry = null;
        reject(Object.assign(new Error(`会话等待超时：${this.sessionId}`), { code: 'GW_TURN_WAIT_TIMEOUT' }));
      }, timeoutMs);
      const entry = { id, resolve, reject, timer, method: 'session/wait', sessionId: this.sessionId };
      this.pending.set(id, entry);
      this.waitEntry = entry;
      try {
        this.#write({ jsonrpc: '2.0', id, method: 'session/wait', params: { sessionId: this.sessionId } });
      } catch (err) {
        clearTimeout(timer);
        this.pending.delete(id);
        this.waitEntry = null;
        reject(err);
      }
    });
  }

  #rejectPending(err) {
    for (const [, p] of this.pending) {
      clearTimeout(p.timer);
      p.reject(Object.assign(new Error(err.message), { code: err.code ?? 'GW_UPSTREAM_ERROR', rpcCode: err.rpcCode }));
    }
    this.pending.clear();
    this.waitEntry = null;
  }

  #dispatch(frame) {
    // 协议分发跑在 socket data 回调里：任何单帧异常都不能击穿网关进程
    try {
      this.#handleFrame(frame);
    } catch (err) {
      process.stderr.write(`[dsh:dispatch] 丢弃异常帧 ${frame?.method ?? frame?.id}: ${err.message}\n`);
    }
  }

  #handleFrame(frame) {
    if (frame.id != null && this.pending.has(frame.id)) {
      const p = this.pending.get(frame.id);
      this.pending.delete(frame.id);
      clearTimeout(p.timer);
      if (p.method === 'session/wait') this.waitEntry = null;
      if (frame.error) {
        p.reject(Object.assign(new Error(frame.error.message), { code: 'GW_UPSTREAM_ERROR', rpcCode: frame.error.code }));
      } else {
        p.resolve(frame.result);
      }
      return;
    }

    if (frame.id != null && frame.method === 'approval/request') {
      if (this.closed) {
        this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome: 'cancelled' } });
        return;
      }
      const reason = frame.params?.reason ?? frame.params?.description ?? '';
      const tool = frame.params?.toolName ?? frame.params?.tool ?? 'unknown';
      Promise.resolve(this.ctx?.awaitApproval?.({ tool, level: 'T3', reason }))
        .then(({ approvalId, promise }) => {
          promise
            .then((verdict) => {
              const outcome = verdict.decision === 'approve' ? 'allowed-once' : 'rejected';
              this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome } });
              this.ctx?.emit?.('AGENT_STEP_ENDED', { step: 'approval', ok: outcome === 'allowed-once', approvalId });
            })
            .catch(() => {
              this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome: 'cancelled' } });
            });
        })
        .catch(() => {
          // 任务已是终态（超时/取消）：应答 cancelled，避免 DSH 侧悬挂
          this.#safeWrite({ jsonrpc: '2.0', id: frame.id, result: { outcome: 'cancelled' } });
        });
      return;
    }

    if (frame.method === 'session.event') {
      if (this.closed) return;
      const sid = frame.params?.sessionId;
      if (sid && this.sessionId && sid !== this.sessionId) return;
      const evt = frame.params?.event ?? {};
      if (process.env.DSH_DEBUG_EVENTS === '1') {
        process.stderr.write(`[dsh:event] ${evt.type} ${JSON.stringify(evt.data ?? null).slice(0, 600)}\n`);
      }
      if (evt.type === 'assistant/message') {
        const text = (evt.data?.message?.content ?? [])
          .filter((c) => c.type === 'text' && c.text)
          .map((c) => c.text)
          .join('\n')
          .trim();
        if (text) this.lastAssistantText = text;
      }
      if (evt.type === 'turn/end' && evt.data?.reason?.kind === 'error') {
        this.turnError = evt.data.reason.error?.message ?? 'DSH 轮次异常结束';
      }
      if (evt.type === 'tool/call') {
        const name = evt.data?.name ?? 'unknown';
        const callId = evt.data?.callId ?? null;
        if (this.ctx?.task) this.ctx.task.toolCallCount = (this.ctx.task.toolCallCount ?? 0) + 1;
        this.ctx?.countToolCall?.().catch((err) => {
          process.stderr.write(`[dsh:tool-count] ${err.code ?? err.message}\n`);
        });
        if (callId) this.toolStarts.set(callId, { name, at: evt.time ?? Date.now() });
        this.ctx?.emit?.('TOOL_CALL_STARTED', {
          toolName: name,
          toolLevel: toolLevel(name),
          caller: this.ctx?.task?.agentProfile ?? null,
          callId,
          dshType: evt.type,
          seq: evt.seq,
        });
        return;
      }
      if (evt.type === 'tool/result') {
        const callId = evt.data?.message?.toolCallId ?? evt.data?.toolCallId ?? null;
        const started = callId ? this.toolStarts.get(callId) : null;
        if (callId) this.toolStarts.delete(callId);
        const ok = evt.data?.message?.isError !== true;
        this.ctx?.emit?.('TOOL_CALL_ENDED', {
          toolName: started?.name ?? 'unknown',
          toolLevel: toolLevel(started?.name),
          ok,
          durationMs: started ? Math.max(0, (evt.time ?? Date.now()) - started.at) : null,
          callId,
          dshType: evt.type,
          seq: evt.seq,
        });
        return;
      }
      const mapped = EVENT_MAP[evt.type];
      if (mapped) this.ctx?.emit?.(mapped, { dshType: evt.type, seq: evt.seq, data: evt.data ?? null });
      return;
    }

    if (frame.method === 'session.status') {
      if (this.closed) return;
      const sid = frame.params?.sessionId;
      if (sid && this.sessionId && sid !== this.sessionId) return;
      this.ctx?.emit?.('AGENT_STEP_STARTED', { step: 'session.status', status: frame.params?.status });
      return;
    }

    if (frame.method === 'subagent.started' || frame.method === 'subagent.finished') {
      if (this.closed) return;
      const sid = frame.params?.sessionId;
      if (sid && this.sessionId && sid !== this.sessionId) return;
      this.ctx?.emit?.('AGENT_STEP_STARTED', { step: frame.method, subagent: frame.params?.id ?? null });
    }
  }

  /** 中止：立即拒绝在途等待，SIGTERM，3s 未退出则 SIGKILL */
  abort(reason = 'cancelled') {
    if (this.closed && this.exitInfo) return this.exited;
    const code = cancelCode(reason);
    this.closed = true;
    this.aborted = true;
    this.terminating = reason;
    if (!this.cancelRequestedAt) this.cancelRequestedAt = new Date().toISOString();
    this.#rejectPending(Object.assign(new Error(`会话已中止：${this.sessionId}`), { code }));
    this.#terminate();
    return this.exited;
  }

  /** 正常结束：先 shutdown，再确保进程退出 */
  async shutdown({ request = true } = {}) {
    if (this.exitInfo) return this.exitInfo;
    this.closed = true;
    if (!this.terminating) this.terminating = 'cancelled';
    if (request && !this.aborted) {
      try {
        await this.#request('shutdown', {}, 1500);
      } catch {
        /* DSH 可能已自行退出或不支持 shutdown */
      }
    }
    this.#terminate();
    return this.exited;
  }

  #terminate() {
    const proc = this.proc;
    if (!proc || proc.exitCode !== null || proc.signalCode != null) return;
    proc.kill('SIGTERM');
    const timer = setTimeout(() => {
      if (proc.exitCode === null && proc.signalCode === null) proc.kill('SIGKILL');
    }, TERM_GRACE_MS);
    timer.unref?.();
    this.exited?.finally?.(() => clearTimeout(timer));
  }
}

export default DshProcess;
