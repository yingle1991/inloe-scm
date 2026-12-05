/**
 * DshRuntime：真实 DSH 运行时入口
 *
 * W2-B1 起一个任务一个 DSH 子进程：DshProcess 负责单进程 JSON-RPC 与事件路由，
 * DshProcessPool 负责全局/租户并发、排队与回收；DshRuntime 负责一次任务编排：
 * 取槽位 → initialize → session/prompt → session/wait → 读结果 → 退出进程。
 *
 * 实测约束（@deepseek-ai/dsh 0.2.2-rc.5）：provider 仅 deepseek-official；
 * initialize 传 approvalRequests: true 才会把审批转给客户端；无 session/cancel。
 */
import path from 'node:path';
import plugin from '../../../plugins/inloe-demo-plugin/src/index.mjs';
import { LIMITS, readScopedBuffer, tryReadScopedJson } from '../../../plugins/inloe-demo-plugin/src/sandbox.mjs';
import { PROMPT_VERSION, buildBidReviewPrompt } from '../prompts/bid-review.mjs';
import { DshProcess } from './dshProcess.mjs';
import { DshProcessPool } from './dshPool.mjs';

// 模型上下文有限：只注入原文前 256KB，超出部分在提示中显式标注
const PROMPT_DOC_BYTES = (() => {
  const n = Number(process.env.INLOE_PROMPT_DOC_BYTES);
  return Number.isInteger(n) && n > 0 ? n : 256 * 1024;
})();

function intEnv(name, fallback) {
  const n = Number(process.env[name]);
  return Number.isInteger(n) && n >= 0 ? n : fallback;
}

export class DshRuntime {
  constructor({
    dshBin,
    dshHome,
    cwd,
    provider,
    model,
    resultRoot,
    startupWaitMs,
    startupTimeoutMs,
    maxProcesses,
    maxProcessesPerTenant,
    queueTimeoutMs,
  } = {}) {
    this.name = 'dsh';
    this.dshBin = dshBin ?? path.resolve(process.cwd(), '../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js');
    this.dshHome = dshHome ?? path.resolve(process.cwd(), '../dsh-runtime/.dsh-home');
    this.cwd = cwd ?? process.cwd();
    this.resultRoot = resultRoot ?? process.env.INLOE_RESULT_ROOT ?? path.resolve(process.cwd(), 'data/results');
    this.storageRoot = process.env.INLOE_STORAGE_ROOT ?? path.resolve(process.cwd(), 'data/files');
    // 实测：provider 必须是 deepseek-official；model 取内置目录 deepseek-flash / deepseek-v4-pro
    this.provider = provider ?? 'deepseek-official';
    this.model = model ?? 'deepseek-flash';
    this.startupTimeoutMs =
      startupTimeoutMs ?? startupWaitMs ?? intEnv('INLOE_DSH_STARTUP_TIMEOUT_MS', 8000);
    this.queueTimeoutMs = queueTimeoutMs ?? intEnv('INLOE_DSH_QUEUE_TIMEOUT_MS', 30000);
    this.pool = new DshProcessPool({
      maxProcesses: maxProcesses ?? intEnv('INLOE_DSH_MAX_PROCESSES', 8),
      maxProcessesPerTenant: maxProcessesPerTenant ?? intEnv('INLOE_DSH_MAX_PROCESSES_PER_TENANT', 4),
      queueTimeoutMs: this.queueTimeoutMs,
      onError: (err) => process.stderr.write(`[dsh:pool] ${err.code ?? err.message}\n`),
    });
    this.processes = new Map(); // sessionId -> DshProcess
    // 进程退出回调：server 用来落 gw_task_execution 的 cancel_requested_at / process_exited_at
    this.onProcessExit = null;
  }

  get stats() {
    return this.pool.stats;
  }

  pidFor(sessionId) {
    return this.processes.get(sessionId)?.pid ?? null;
  }

  async invokeTool(name, args, ctx) {
    // 真实模式下工具由 DSH 插件树调用；此处保留同名实现用于自检与 mock 对齐
    return plugin.invoke(name, args, ctx);
  }

  #queueBudget(task) {
    const deadline = task.timeoutAt ? Date.parse(task.timeoutAt) : NaN;
    if (!Number.isFinite(deadline)) return this.queueTimeoutMs;
    return Math.max(1, Math.min(this.queueTimeoutMs, deadline - Date.now()));
  }

  async start(ctx) {
    const taskId = ctx.task.taskId;
    const tenantId = ctx.task.tenantId ?? 'default';
    // 会话 id 由 INLOE 生成并复用：同一任务重试不会新建会话
    const sessionId = `sess_${taskId}`;

    const lease = await this.pool.acquire({ taskId, tenantId, timeoutMs: this.#queueBudget(ctx.task) });
    let proc = null;
    let initialized = false;
    let succeeded = false;
    try {
      proc = new DshProcess({
        dshBin: this.dshBin,
        dshHome: this.dshHome,
        cwd: this.cwd,
        provider: this.provider,
        model: this.model,
        startupTimeoutMs: this.startupTimeoutMs,
        ctx,
      });
      this.pool.attach(taskId, proc);
      this.processes.set(sessionId, proc);

      await proc.initialize();
      initialized = true;
      proc.beginSession(sessionId);
      await ctx.onSessionStart?.(sessionId, { pid: proc.pid });

      await proc.prompt(await this.#buildPrompt(ctx.task), 30000);

      // 等待本轮结束；期间事件由 session.event 通知实时推送。
      // 等待上限与任务截止时间对齐，避免本地等待先于任务超时误判。
      const deadline = ctx.task.timeoutAt ? Date.parse(ctx.task.timeoutAt) : NaN;
      const waitMs = Number.isFinite(deadline) ? Math.max(1000, deadline - Date.now()) : 120000;
      try {
        await proc.waitForSession(waitMs);
      } catch (err) {
        const code = ['GW_TASK_TIMEOUT', 'GW_TASK_CANCELLED'].includes(err.code)
          ? err.code
          : err.code === 'GW_TURN_WAIT_TIMEOUT'
            ? 'GW_TASK_TIMEOUT'
            : err.code ?? 'GW_TURN_WAIT_FAILED';
        throw Object.assign(new Error(err.message), { code });
      }

      if (proc.turnError) throw Object.assign(new Error(proc.turnError), { code: 'DSH_TURN_FAILED' });

      // 真实轮次中结果由 inloe_result_submit 工具落盘，网关在轮次结束后读回；
      // 插件树尚未挂载时，退回使用模型最后一条文本回答，避免真实轮次白跑
      let result = await this.#loadResult(taskId);
      if (!result && proc.lastAssistantText) {
        result = {
          taskId,
          agentProfile: ctx.task.agentProfile,
          status: 'succeeded',
          summary: proc.lastAssistantText,
          clauses: [],
          generatedBy: { runtime: 'dsh', model: this.model, source: 'assistant-text' },
        };
      }
      if (!result) {
        throw Object.assign(
          new Error(`DSH 轮次已结束但未提交结果（${path.join(this.resultRoot, `${taskId}.json`)} 不存在）`),
          { code: 'GW_RESULT_NOT_SUBMITTED' },
        );
      }
      result.promptVersion = result.promptVersion ?? PROMPT_VERSION;
      await ctx.setResult(result);
      succeeded = true;
      return { sessionId };
    } catch (err) {
      // ERROR_RAISED 由 server.runTask 统一上报，避免同一失败重复发事件
      throw Object.assign(err, { code: err.code ?? 'GW_UPSTREAM_ERROR' });
    } finally {
      this.processes.delete(sessionId);
      if (proc) {
        try {
          await proc.shutdown({ request: initialized && !proc.aborted });
        } catch {
          /* 进程已退出或已被中止 */
        }
        if (proc.proc && this.onProcessExit) {
          try {
            await this.onProcessExit({
              taskId,
              tenantId,
              sessionId,
              ...proc.timings,
              reason: succeeded ? 'completed' : proc.timings.reason,
            });
          } catch (err) {
            process.stderr.write(`[dsh:exit-hook] ${err.code ?? err.message}\n`);
          }
        }
      }
      lease.release();
    }
  }

  async #buildPrompt(task) {
    const requirements = task.input?.requirements ?? '解析招标文件并识别资格条件与评分标准';
    const fileId = task.input?.fileIds?.[0];
    let docText = '';
    if (fileId) {
      try {
        const { buffer } = await readScopedBuffer(this.storageRoot, fileId, { maxBytes: LIMITS.maxDocumentBytes });
        docText = buffer.subarray(0, PROMPT_DOC_BYTES).toString('utf8');
        if (buffer.length > PROMPT_DOC_BYTES) {
          docText += `\n\n[原文共 ${buffer.length} 字节，受模型上下文限制，仅注入前 ${PROMPT_DOC_BYTES} 字节；请只基于以上内容作答。]`;
        }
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

  // 指定 sessionId 时只中止该任务（排队则出队，运行则终止其进程）；不传参关闭整个池。
  cancel(sessionId, reason = 'cancelled') {
    if (!sessionId) {
      this.pool.close(reason);
      return;
    }
    this.cancelTask(String(sessionId).replace(/^sess_/, ''), reason);
  }

  cancelTask(taskId, reason = 'cancelled') {
    this.pool.cancel(taskId, reason);
  }
}

/** 独立握手探针：只验证 initialize 是否被接受，不发起模型调用 */
export async function probeHandshake(opts = {}) {
  const proc = new DshProcess({
    dshBin: opts.dshBin ?? path.resolve(process.cwd(), '../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js'),
    dshHome: opts.dshHome ?? path.resolve(process.cwd(), '../dsh-runtime/.dsh-home'),
    cwd: opts.cwd,
    provider: opts.provider,
    model: opts.model,
    startupTimeoutMs: opts.startupTimeoutMs ?? opts.startupWaitMs,
    ctx: null,
  });
  try {
    proc.spawn();
    await proc.initialize();
    return { ok: true, provider: proc.provider, model: proc.model };
  } catch (err) {
    return { ok: false, code: err.code ?? 'UNKNOWN', message: err.message };
  } finally {
    await proc.shutdown({ request: false }).catch(() => {});
  }
}

export default DshRuntime;
