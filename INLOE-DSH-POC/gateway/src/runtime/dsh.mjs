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
import { tmpdir } from 'node:os';
import { rm } from 'node:fs/promises';
import plugin from '../../../plugins/inloe-demo-plugin/src/index.mjs';
import { LIMITS, readScopedBuffer, tryReadScopedJson } from '../../../plugins/inloe-demo-plugin/src/sandbox.mjs';
import { PROMPT_VERSION, buildBidReviewPrompt } from '../prompts/bid-review.mjs';
import { PROMPT_VERSION as TENDER_CHECK_PROMPT_VERSION, buildTenderCheckPrompt } from '../prompts/tender-check.mjs';
import { PROMPT_VERSION as BID_DOMAIN_PROMPT_VERSION, buildBidDomainReviewPrompt } from '../prompts/bid-domain-review.mjs';
import { PROMPT_VERSION as BID_ASK_PROMPT_VERSION, buildBidAskPrompt, isSkillAllowedForTools } from '../prompts/bid-ask.mjs';
import { isBbmgTaskType, bbmgPromptVersion, buildBbmgPrompt } from '../profiles/bbmg.mjs';
import {
  isSolutionTaskType,
  solutionPromptVersion,
  solutionKnowledgeBase,
  buildSolutionPrompt,
} from '../profiles/solutions.mjs';
import {
  APP_BUILDER_PROMPT_VERSION,
  buildAppBuilderPrompt,
  isAppBuilderTaskType,
} from '../profiles/appBuilderProfile.mjs';
import { mergeSolutionSkills, renderSolutionSkillDir, skillProfileFor } from '../profiles/solutionSkills.mjs';
import { createSolutionSkillStore } from '../store/skillStore.mjs';
import { bidRoleForAllowlist, mintBidToken } from '../bidToken.mjs';
import { parseAnalysisJson } from '../results/tenderAnalysis.mjs';
import { normalizeBidAskResult, parseBidAskAnswer } from '../results/bidAsk.mjs';
import { salvageSubmittedResult } from '../results/salvage.mjs';
import { syncModelPatch } from '../modelPatch.mjs';
import { DshProcess } from './dshProcess.mjs';
import { DshProcessPool } from './dshPool.mjs';
import { DshWatchdog } from './dshWatchdog.mjs';

// 模型上下文有限：只注入原文前 256KB，超出部分在提示中显式标注
const PROMPT_DOC_BYTES = (() => {
  const n = Number(process.env.INLOE_PROMPT_DOC_BYTES);
  return Number.isInteger(n) && n > 0 ? n : 256 * 1024;
})();

function intEnv(name, fallback) {
  const n = Number(process.env[name]);
  return Number.isInteger(n) && n >= 0 ? n : fallback;
}

// 模型服务商偶发 5xx/限流/链路抖动：DSH 提示可直接发 continue 续跑
// 网络类（ECONNRESET/TLS 中断等）真实压测中出现过：上游连接在 TLS 握手前被重置，属可重试
// UND_ERR_SOCKET / other side closed：长思考流式读取中上游主动断开连接
const TRANSIENT_MODEL_ERROR = /(temporarily unavailable|overloaded|rate.?limit|too many requests|\b(429|502|503|504)\b|ECONNRESET|ECONNREFUSED|EPIPE|ETIMEDOUT|ENOTFOUND|EAI_AGAIN|socket hang up|network socket disconnected|secure TLS connection|request timed out|connect timeout|UND_ERR_CONNECT_TIMEOUT|UND_ERR_SOCKET|other side closed)/i;
// tool 参数 JSON 在流中途结束：长结果偶发缺尾部括号，补一次「重新完整提交」有较大概率成功
const TRUNCATED_TOOL_OUTPUT = /(Unterminated|Unexpected end of (?:JSON|input)|at position \d+)/i;
const TRUNCATED_RETRY_PROMPT = '上一次提交的结果 JSON 不完整（括号未闭合）。请直接重新调用 inloe_result_submit，一次性提交完整且合法的 JSON 结果对象；不要重复已完成的检索与分析步骤。';

export function isTransientModelError(message) {
  return TRANSIENT_MODEL_ERROR.test(String(message ?? ''));
}

export function isTruncatedToolOutput(message) {
  return TRUNCATED_TOOL_OUTPUT.test(String(message ?? ''));
}

export function classifyTurnError(message) {
  const text = String(message ?? '');
  if (TRUNCATED_TOOL_OUTPUT.test(text)) {
    return {
      code: 'DSH_OUTPUT_TRUNCATED',
      message: `模型输出被截断，结果 JSON 不完整：${text.slice(0, 300)}`,
    };
  }
  return { code: 'DSH_TURN_FAILED', message: text };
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
    modelSettings,
    skillStore,
    skillRoot,
    dshProfile,
  } = {}) {
    this.name = 'dsh';
    this.dshBin = dshBin ?? path.resolve(process.cwd(), '../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js');
    this.dshHome = dshHome ?? path.resolve(process.cwd(), '../dsh-runtime/.dsh-home');
    this.cwd = cwd ?? process.cwd();
    this.dshProfile = dshProfile ?? 'sdk';
    // 前端配置的模型服务商；null 时完全沿用环境变量
    this.modelSettings = modelSettings ?? null;
    // 行业方案技能维护存储；缺省为内存存储（仅内置默认技能）
    this.skillStore = skillStore ?? createSolutionSkillStore({ mode: 'memory' });
    this.skillRoot = skillRoot ?? process.env.INLOE_SKILL_ROOT ?? path.join(tmpdir(), 'inloe-skills');
    this.resultRoot = resultRoot ?? process.env.INLOE_RESULT_ROOT ?? path.resolve(process.cwd(), 'data/results');
    this.storageRoot = process.env.INLOE_STORAGE_ROOT ?? path.resolve(process.cwd(), 'data/files');
    // 实测：provider 必须是 deepseek-official；model 取内置目录 deepseek-flash / deepseek-v4-pro
    this.provider = provider ?? 'deepseek-official';
    this.model = model ?? 'deepseek-flash';
    this.startupTimeoutMs =
      startupTimeoutMs ?? startupWaitMs ?? intEnv('INLOE_DSH_STARTUP_TIMEOUT_MS', 8000);
    this.queueTimeoutMs = queueTimeoutMs ?? intEnv('INLOE_DSH_QUEUE_TIMEOUT_MS', 30000);
    this.bidApiBaseUrl = process.env.INLOE_BID_API_BASE_URL ?? 'http://127.0.0.1:8080';
    this.bidTokenTtlSeconds = intEnv('INLOE_BID_TOKEN_TTL_SECONDS', 21600);
    this.pool = new DshProcessPool({
      maxProcesses: maxProcesses ?? intEnv('INLOE_DSH_MAX_PROCESSES', 8),
      maxProcessesPerTenant: maxProcessesPerTenant ?? intEnv('INLOE_DSH_MAX_PROCESSES_PER_TENANT', 4),
      queueTimeoutMs: this.queueTimeoutMs,
      onError: (err) => process.stderr.write(`[dsh:pool] ${err.code ?? err.message}\n`),
    });
    this.processes = new Map(); // sessionId -> DshProcess
    // 网关被 SIGKILL 时由 detached 看门狗清杀 DSH 子进程（A1）；首次 track 才真正拉起
    this.watchdog = new DshWatchdog();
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
    const startedAt = Date.now();
    const taskId = ctx.task.taskId;
    const tenantId = ctx.task.tenantId ?? 'default';
    // 会话 id 由 INLOE 生成并复用：同一任务重试不会新建会话
    const sessionId = `sess_${taskId}`;
    const modelPlan = await this.#resolveModelPlan(ctx.task);

    const lease = await this.pool.acquire({ taskId, tenantId, timeoutMs: this.#queueBudget(ctx.task) });
    let proc = null;
    let activeSessionId = sessionId;
    let initialized = false;
    let succeeded = false;
    let skillContext = null;
    let usingFallback = false;
    const untrack = (target) => {
      for (const [sid, mapped] of this.processes) {
        if (mapped === target) this.processes.delete(sid);
      }
    };
    try {
      skillContext = await this.#prepareTaskSkills(ctx.task);
      const toolEnv = this.#toolEnv(ctx.task, skillContext);
      const envVars = { ...(modelPlan?.env ?? {}), ...toolEnv };
      const fallback = modelPlan?.fallback?.provider && modelPlan?.fallback?.model
        ? { provider: modelPlan.fallback.provider, model: modelPlan.fallback.model }
        : null;
      const fallbackAvailable = Boolean(
        fallback
        && (fallback.provider !== (modelPlan?.provider ?? this.provider)
          || fallback.model !== (modelPlan?.model ?? this.model)),
      );
      const makeProcess = ({ provider, model }) => {
        const next = new DshProcess({
          dshBin: this.dshBin,
          dshHome: this.dshHome,
          cwd: this.cwd,
          provider,
          model,
          startupTimeoutMs: this.startupTimeoutMs,
          envVars,
          watchdog: this.watchdog,
          ctx,
        });
        this.pool.attach(taskId, next);
        return next;
      };

      proc = makeProcess({
        provider: modelPlan?.provider ?? this.provider,
        model: modelPlan?.model ?? this.model,
      });
      this.processes.set(sessionId, proc);

      await proc.initialize();
      initialized = true;
      proc.beginSession(sessionId);
      await ctx.onSessionStart?.(sessionId, { pid: proc.pid });

      const fullPrompt = await this.#buildPrompt(ctx.task, skillContext);
      await proc.prompt(fullPrompt, 30000);

      // 等待本轮结束；期间事件由 session.event 通知实时推送。
      // 生产实测：模型服务偶发不可用时 DSH 会以 turn/end(error) 结束，可发 continue 续跑。
      let maxRetries = fallbackAvailable
        ? intEnv('INLOE_DSH_PRIMARY_RETRIES', 1)
        : intEnv('INLOE_DSH_MODEL_RETRIES', 2);
      let retry = 0;
      for (;;) {
        // 等待上限与任务截止时间对齐，避免本地等待先于任务超时误判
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

        // 结果已落盘时忽略迟到的轮次错误，避免已完成的分析被判失败
        if (await this.#loadResult(taskId)) {
          proc.turnError = null;
          break;
        }
        if (!proc.turnError) break;
        const message = String(proc.turnError);
        const truncated = isTruncatedToolOutput(message);
        // 长结果偶发少写闭合括号：报错自带完整参数原文，先尝试只修复定界符，成功即采用，免去整轮重跑。
        // 需要 T3 审批的任务：抢救后补一次人工审批，批准才采用，不绕过审批。
        if (truncated) {
          const salvaged = salvageSubmittedResult(message);
          if (salvaged) {
            let approvalId = null;
            if (ctx.task.approvalRequired) {
              try {
                const request = await ctx.awaitApproval({
                  tool: 'inloe_result_submit',
                  level: 'T3',
                  reason: '模型输出 JSON 不完整，已自动修复定界符，待审批采用修复后的结果',
                });
                approvalId = request.approvalId;
                const verdict = await request.promise;
                if (verdict?.decision !== 'approve') {
                  throw Object.assign(new Error('已拒绝采用自动修复的分析结果'), { code: 'APPROVAL_REJECTED' });
                }
              } catch (err) {
                throw Object.assign(new Error(`抢救结果未获审批：${err.message}`), {
                  code: err.code ?? 'APPROVAL_FAILED',
                });
              }
            }
            await ctx.emit?.('AGENT_STEP_STARTED', {
              step: 'salvage',
              reason: ctx.task.approvalRequired
                ? '结果 JSON 缺闭合括号，已自动修复并经人工审批采用'
                : '结果 JSON 缺闭合括号，已自动修复后采用',
              approvalId,
              repairs: salvaged.repairs,
              argsLength: salvaged.argsLength,
              model: proc.model,
              provider: proc.provider,
            });
            proc.salvagedResult = { ...salvaged.result, meta: { ...(salvaged.result.meta ?? {}), recovered: 'salvage' } };
            ctx.recordSalvage?.({ repairs: salvaged.repairs });
            proc.turnError = null;
            break;
          }
        }
        const transient = !truncated && isTransientModelError(message);
        if (proc.aborted || (!truncated && !transient)) {
          const failure = classifyTurnError(message);
          throw Object.assign(new Error(failure.message), { code: failure.code });
        }
        if (retry >= maxRetries) {
          if (transient && fallbackAvailable && !usingFallback) {
            const deadline = ctx.task.timeoutAt ? Date.parse(ctx.task.timeoutAt) : NaN;
            const minRemaining = intEnv('INLOE_DSH_FALLBACK_MIN_REMAINING_MS', 5000);
            if (Number.isFinite(deadline) && deadline - Date.now() < minRemaining) {
              const failure = classifyTurnError(message);
              throw Object.assign(new Error(failure.message), { code: failure.code });
            }
            const primaryProc = proc;
            const errorSummary = message.length > 300 ? `${message.slice(0, 299)}…` : message;
            await ctx.emit?.('AGENT_STEP_STARTED', {
              step: 'fallback',
              from: { provider: primaryProc.provider, model: primaryProc.model },
              to: { provider: fallback.provider, model: fallback.model },
              reason: '主模型上游异常，切换备用模型续跑',
              error: errorSummary,
              provider: fallback.provider,
              model: fallback.model,
            });
            ctx.recordRetry?.('model-fallback');
            try {
              await primaryProc.shutdown({ request: false });
            } catch {
              /* 主进程可能已自行退出 */
            }
            untrack(primaryProc);
            initialized = false;

            // 备用模型必须新起子进程（DSH 无运行时切换模型接口），再恢复同一会话续跑
            let backupProc = makeProcess(fallback);
            let resumed = false;
            try {
              await backupProc.initialize();
              try {
                await backupProc.resumeSession(sessionId, 30000);
                resumed = true;
              } catch (resumeErr) {
                await backupProc.shutdown({ request: false }).catch(() => {});
                backupProc = null;
                // 只有主进程未产生工具调用/审批/抢救结果时，才允许新会话完整重跑，避免重复副作用
                if (primaryProc.toolCallCount > 0
                  || primaryProc.approvalRequestCount > 0
                  || primaryProc.salvagedResult) {
                  throw Object.assign(
                    new Error(`主模型异常且备用模型无法恢复会话，主模型已产生执行记录，不能安全重跑：${resumeErr.message}`),
                    { code: 'GW_MODEL_FALLBACK_FAILED' },
                  );
                }
                const freshSessionId = `${sessionId}_fallback`;
                backupProc = makeProcess(fallback);
                await backupProc.initialize();
                backupProc.beginSession(freshSessionId);
                activeSessionId = freshSessionId;
                initialized = true;
                this.processes.set(freshSessionId, backupProc);
                await ctx.onSessionStart?.(freshSessionId, { pid: backupProc.pid });
                await backupProc.prompt(fullPrompt, 30000);
              }
              if (resumed) {
                activeSessionId = sessionId;
                initialized = true;
                this.processes.set(sessionId, backupProc);
                await backupProc.prompt('continue', 30000);
              }
            } catch (switchErr) {
              if (backupProc) {
                await backupProc.shutdown({ request: false }).catch(() => {});
                untrack(backupProc);
              }
              if (switchErr.code === 'GW_MODEL_FALLBACK_FAILED') throw switchErr;
              const code = ['GW_TASK_TIMEOUT', 'GW_TASK_CANCELLED'].includes(switchErr.code)
                ? switchErr.code
                : 'GW_MODEL_FALLBACK_FAILED';
              throw Object.assign(
                new Error(`切换备用模型失败：${switchErr.message}（主模型原因：${errorSummary}）`),
                { code },
              );
            }

            proc = backupProc;
            usingFallback = true;
            retry = 0;
            maxRetries = intEnv('INLOE_DSH_FALLBACK_RETRIES', 1);
            proc.turnError = null;
            continue;
          }
          const failure = classifyTurnError(message);
          throw Object.assign(new Error(failure.message), { code: failure.code });
        }
        proc.turnError = null;
        const retryDelayMs = intEnv('INLOE_DSH_RETRY_DELAY_MS', 5000) * (retry === 0 ? 1 : 4);
        ctx.recordRetry?.(truncated ? 'output-truncated' : 'model-transient');
        await ctx.emit?.('AGENT_STEP_STARTED', {
          step: 'retry',
          retry: retry + 1,
          maxRetries,
          delayMs: retryDelayMs,
          reason: truncated ? '结果 JSON 不完整，要求重新完整提交' : '模型服务临时不可用，自动继续',
          error: message.length > 300 ? `${message.slice(0, 299)}…` : message,
          model: proc.model,
          provider: proc.provider,
        });
        await new Promise((resolve) => setTimeout(resolve, retryDelayMs));
        proc.nextTurnNote = truncated ? 'auto-retry-truncated' : 'auto-retry';
        await proc.prompt(truncated ? TRUNCATED_RETRY_PROMPT : 'continue', 30000);
        retry += 1;
      }

      // 真实轮次中结果由 inloe_result_submit 工具落盘，网关在轮次结束后读回；
      // 插件树尚未挂载时，退回使用模型最后一条文本回答，避免真实轮次白跑
      let result = (await this.#loadResult(taskId)) ?? proc.salvagedResult;
      if (!result && proc.lastAssistantText) {
        const askAnswer = ctx.task.taskType === 'bid-ask' ? parseBidAskAnswer(proc.lastAssistantText) : null;
        if (askAnswer) {
          result = normalizeBidAskResult({ ...askAnswer, taskId }, { task: ctx.task });
        } else if (isAppBuilderTaskType(ctx.task.taskType)) {
          // 应用工坊兜底：模型直接输出结果信封 JSON；否则包装为摘要，由 setResult 校验
          result = parseAnalysisJson(proc.lastAssistantText) ?? {
            taskId,
            status: 'ok',
            data: {
              summary: proc.lastAssistantText.slice(0, 1200),
              deployed: false,
            },
            issues: [],
          };
        } else if (isBbmgTaskType(ctx.task.taskType) || isSolutionTaskType(ctx.task.taskType)) {
          // BBMG/行业方案兜底只接受模型直接输出的信封 JSON；结构不合法时由 setResult 校验拒绝
          result = parseAnalysisJson(proc.lastAssistantText) ?? null;
        } else {
          result = parseAnalysisJson(proc.lastAssistantText) ?? {
            taskId,
            agentProfile: ctx.task.agentProfile,
            status: 'succeeded',
            summary: proc.lastAssistantText,
            generatedBy: { runtime: 'dsh', model: proc.model, source: 'assistant-text' },
          };
        }
      }
      if (!result) {
        throw Object.assign(
          new Error(`DSH 轮次已结束但未提交结果（${path.join(this.resultRoot, `${taskId}.json`)} 不存在）`),
          { code: 'GW_RESULT_NOT_SUBMITTED' },
        );
      }
      result.promptVersion = result.promptVersion
        ?? (ctx.task.taskType === 'BID_TENDER_CHECK'
          ? TENDER_CHECK_PROMPT_VERSION
          : ctx.task.taskType === 'bid-domain-review'
            ? BID_DOMAIN_PROMPT_VERSION
            : ctx.task.taskType === 'bid-ask'
              ? BID_ASK_PROMPT_VERSION
              : isAppBuilderTaskType(ctx.task.taskType)
                ? APP_BUILDER_PROMPT_VERSION
                : isBbmgTaskType(ctx.task.taskType)
                ? bbmgPromptVersion(ctx.task.taskType)
                : isSolutionTaskType(ctx.task.taskType)
                  ? solutionPromptVersion(ctx.task.taskType)
                  : PROMPT_VERSION);
      // 工具提交的结果通常不带运行时元信息，由网关补齐，契约里 generatedBy/model 不依赖模型自觉
      const meta = result.generatedBy && typeof result.generatedBy === 'object' ? result.generatedBy : {};
      result.generatedBy = {
        ...meta,
        runtime: meta.runtime || 'dsh',
        // 备用模型产出的结果必须如实记录实际 provider/model
        model: usingFallback ? proc.model : (meta.model || proc.model),
        provider: usingFallback ? proc.provider : (meta.provider || proc.provider),
      };
      if (result.elapsedMs == null) result.elapsedMs = Date.now() - startedAt;
      await ctx.setResult(result);
      succeeded = true;
      return { sessionId: activeSessionId };
    } catch (err) {
      // ERROR_RAISED 由 server.runTask 统一上报，避免同一失败重复发事件
      throw Object.assign(err, { code: err.code ?? 'GW_UPSTREAM_ERROR' });
    } finally {
      this.processes.delete(sessionId);
      if (proc) {
        untrack(proc);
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
              sessionId: activeSessionId,
              ...proc.timings,
              reason: succeeded ? 'completed' : proc.timings.reason,
            });
          } catch (err) {
            process.stderr.write(`[dsh:exit-hook] ${err.code ?? err.message}\n`);
          }
        }
      }
      lease.release();
      if (skillContext?.root) {
        await rm(skillContext.root, { recursive: true, force: true }).catch(() => {});
      }
    }
  }

  /**
   * 行业方案 / 招采问数任务：按租户 merge 内置技能 + 维护覆盖层，渲染本任务专属 SKILL.md 目录。
   * 目录通过 DSH_BUNDLED_SKILL_DIR 注入子进程，仅本任务可见，任务结束后清理。
   */
  async #prepareTaskSkills(task) {
    const profile = skillProfileFor(task.taskType);
    if (!profile) return null;
    try {
      const overrides = await this.skillStore.list(task.tenantId ?? 'default', profile.templateId);
      let skills = mergeSolutionSkills(profile.skills, overrides);
      const allowlist = Array.isArray(task.toolAllowlist) && task.toolAllowlist.length > 0
        ? task.toolAllowlist
        : null;
      if (task.taskType === 'bid-ask' && allowlist) {
        skills = skills.filter((skill) => isSkillAllowedForTools(skill, allowlist));
      }
      const safeTaskId = String(task.taskId ?? `task_${Date.now()}`).replace(/[^A-Za-z0-9_.-]/g, '_');
      const root = path.join(this.skillRoot, safeTaskId);
      const active = await renderSolutionSkillDir({ root, skills });
      return { root, skills, active };
    } catch (err) {
      throw Object.assign(new Error(`加载数字员工技能失败：${err.message}`), {
        code: err.code ?? 'GW_SKILL_LOAD_FAILED',
      });
    }
  }

  /**
   * 任务级模型解析：数据库配置优先；自定义路由在启动子进程前写入 profile patch。
   * patch 写入失败时，若本次选中的是需要注册的自定义服务商则直接失败，避免模型悄悄换回官方。
   */
  async #resolveModelPlan(task) {
    if (!this.modelSettings) return null;
    let plan;
    try {
      plan = await this.modelSettings.plan(task);
    } catch (err) {
      throw Object.assign(new Error(err.message), { code: err.code ?? 'GW_MODEL_SETTINGS_FAILED' });
    }
    if (!plan?.patch?.length) return plan;
    try {
      await syncModelPatch({ dshHome: this.dshHome, profile: this.dshProfile, providers: plan.patch });
    } catch (err) {
      const customSelected = plan.provider && plan.provider !== 'deepseek-official';
      if (customSelected) {
        throw Object.assign(
          new Error(`模型路由写入 DSH 配置失败：${err.code ?? err.message}`),
          { code: 'GW_MODEL_PATCH_FAILED' },
        );
      }
      process.stderr.write(`[gateway:model] patch 同步失败（本任务使用官方模型）：${err.code ?? err.message}\n`);
    }
    return plan;
  }

  /** 工具白名单、技能目录与内部令牌只注入本任务子进程；令牌不落库、不进日志。 */
  #toolEnv(task, skillContext = null) {
    const allowlist = Array.isArray(task.toolAllowlist) && task.toolAllowlist.length > 0
      ? task.toolAllowlist
      : null;
    const env = {};
    if (skillContext?.root) env.DSH_BUNDLED_SKILL_DIR = skillContext.root;
    if (!allowlist) return env;
    env.INLOE_TASK_ALLOWLIST = JSON.stringify(allowlist);
    const kbScopeIds = solutionKnowledgeBase(task.taskType)?.knowledgebaseIds ?? null;
    if (kbScopeIds?.length) env.INLOE_KB_SCOPE_IDS = JSON.stringify(kbScopeIds);
    const role = bidRoleForAllowlist(allowlist);
    if (!role) return env;
    const secret = process.env.INLOE_INTERNAL_TOKEN_SECRET;
    if (!secret) {
      const err = new Error('INLOE_INTERNAL_TOKEN_SECRET 未配置，无法签发招采工具内部令牌');
      err.code = 'GW_INTERNAL_TOKEN_MISSING';
      throw err;
    }
    env.INLOE_BID_API_BASE_URL = this.bidApiBaseUrl;
    env.INLOE_BID_TOKEN = mintBidToken({
      tenantId: task.tenantId ?? 'default',
      orgId: task.orgId ?? undefined,
      projectId: task.projectId,
      taskId: task.taskId,
      userId: task.createdBy ?? undefined,
      role,
      secret,
      kbScopeIds: kbScopeIds ?? undefined,
      ttlSeconds: this.bidTokenTtlSeconds,
    });
    return env;
  }

  async #buildPrompt(task, skillContext = null) {
    if (isAppBuilderTaskType(task.taskType)) {
      return buildAppBuilderPrompt({
        task,
        requirements: task.input?.requirements,
        history: task.input?.history,
        pageContext: task.input?.pageContext ?? null,
        skills: skillContext?.skills ?? null,
      });
    }
    if (isBbmgTaskType(task.taskType)) {
      const fileId = task.input?.fileIds?.[0];
      let payloadText = '';
      if (fileId) {
        const { buffer } = await readScopedBuffer(this.storageRoot, fileId, { maxBytes: LIMITS.maxDocumentBytes });
        payloadText = buffer.toString('utf8');
      } else if (typeof task.input?.requirements === 'string') {
        payloadText = task.input.requirements;
      } else if (task.input?.requirements) {
        payloadText = JSON.stringify(task.input.requirements);
      }
      return buildBbmgPrompt({ task, payloadText });
    }
    if (isSolutionTaskType(task.taskType)) {
      const parts = [];
      const fileIds = Array.isArray(task.input?.fileIds) ? task.input.fileIds.slice(0, 5) : [];
      for (const fileId of fileIds) {
        try {
          const { buffer } = await readScopedBuffer(this.storageRoot, fileId, { maxBytes: LIMITS.maxDocumentBytes });
          const limit = Math.min(PROMPT_DOC_BYTES, 64 * 1024);
          let docText = buffer.subarray(0, limit).toString('utf8');
          if (buffer.length > limit) {
            docText += `\n\n[附件 ${fileId} 共 ${buffer.length} 字节，受模型上下文限制仅注入前 ${limit} 字节]`;
          }
          parts.push(`【附件 ${fileId}】\n${docText}`);
        } catch (err) {
          process.stderr.write(`[gateway] 行业方案附件读取被沙箱拒绝 fileId=${fileId} code=${err.code ?? 'UNKNOWN'}\n`);
        }
      }
      if (task.input?.requirements != null) {
        parts.push(typeof task.input.requirements === 'string'
          ? task.input.requirements
          : JSON.stringify(task.input.requirements));
      }
      return buildSolutionPrompt({ task, payloadText: parts.join('\n\n'), skills: skillContext?.skills ?? null });
    }
    if (task.taskType === 'bid-ask') {
      return buildBidAskPrompt({
        task,
        requirements: task.input?.requirements,
        documentId: task.input?.documentId ?? task.input?.documentIds?.[0],
        history: task.input?.history,
        pageContext: task.input?.pageContext ?? null,
        skills: skillContext?.skills ?? null,
      });
    }
    if (task.taskType === 'bid-domain-review') {
      return buildBidDomainReviewPrompt({
        task,
        fileIds: task.input?.fileIds ?? [],
        documentId: task.input?.documentId ?? task.input?.documentIds?.[0],
        subject: task.input?.subject,
        kind: task.input?.kind,
        assist: task.input?.assist,
        requirements: task.input?.requirements,
      });
    }
    const tenderCheck = task.taskType === 'BID_TENDER_CHECK';
    const requirements = task.input?.requirements
      ?? (tenderCheck
        ? '按标注清单逐条检查招标文件是否合规合法，并校验分值合计、前后表述一致性等一般逻辑，输出逐条判定结果与一般逻辑问题'
        : '完整解析招标文件：项目概况、资格条件（含否决项）、评分办法与分值、废标/合规风险、需澄清问题，并给出原文定位');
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
    const checklist = task.input?.checklist ?? null;
    return tenderCheck
      ? buildTenderCheckPrompt({ task, fileId, docText, requirements, checklist })
      : buildBidReviewPrompt({ task, fileId, docText, requirements, checklist });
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
