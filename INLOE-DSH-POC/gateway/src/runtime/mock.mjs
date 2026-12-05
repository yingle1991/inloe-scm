/**
 * Mock Runtime：确定性模拟 DSH SDK 会话
 * 用途：在没有模型凭据的环境下，验证网关契约、状态机、事件流与审批回合。
 * 与 DshRuntime 实现同一接口（start / invokeTool / cancel），替换时业务侧零改动。
 */
import { randomUUID } from 'node:crypto';
import plugin from '../../../plugins/inloe-demo-plugin/src/index.mjs';

const CONFIDENCE = ['已核验', '高可信', '待人工确认', '存疑', '无法核验'];

export class MockRuntime {
  constructor({ stepDelayMs = 60 } = {}) {
    this.name = 'mock';
    this.stepDelayMs = stepDelayMs;
    this.sessions = new Map();
  }

  async invokeTool(name, args, ctx) {
    return plugin.invoke(name, args, ctx);
  }

  async start(ctx) {
    const sessionId = `sess_${randomUUID().replace(/-/g, '').slice(0, 16)}`;
    const state = { cancelled: false };
    this.sessions.set(sessionId, state);
    const wait = (ms) => new Promise((r) => setTimeout(r, ms));

    // 不阻塞调用方：后台推进
    (async () => {
      const { task } = ctx;
      const fileId = task.input?.fileIds?.[0];
      const t0 = Date.now();

      ctx.emit('AGENT_STEP_STARTED', { step: 1, name: '准备上下文', sessionId });
      await wait(this.stepDelayMs);
      ctx.emit('AGENT_STEP_STARTED', { step: 2, name: '确认项目上下文', sessionId });
      const project = await ctx.tool('inloe_project_query', { projectId: task.projectId });
      ctx.emit('AGENT_STEP_ENDED', { step: 2, ok: true });

      ctx.emit('AGENT_STEP_STARTED', { step: 3, name: '解析招标文件', sessionId });
      const parsed = await ctx.tool('inloe_document_parse', { fileId, projectId: task.projectId });
      const clauses = parsed.blocks
        .filter((b) => b.clause)
        .slice(0, 5)
        .map((b, i) => ({
          clause: b.clause,
          page: b.page,
          text: b.text.slice(0, 40),
          confidence: CONFIDENCE[i % CONFIDENCE.length],
          evidence: {
            documentId: parsed.documentId,
            version: parsed.version,
            page: b.page,
            hash: parsed.hash,
          },
        }));
      ctx.emit('AGENT_STEP_ENDED', { step: 3, ok: true, blockCount: parsed.blockCount });

      const result = {
        taskId: task.taskId,
        agentProfile: task.agentProfile,
        status: 'succeeded',
        summary: `解析 ${parsed.pageCount} 页、${parsed.blockCount} 个文本块，识别 ${clauses.length} 条候选条款`,
        project: project.name,
        clauses,
        generatedBy: { runtime: 'mock', model: 'deepseek-chat(占位)', template: 'bid-analysis@v0.1' },
        elapsedMs: Date.now() - t0,
      };

      if (state.cancelled) return;

      if (task.approvalRequired) {
        const { approvalId, promise } = await ctx.awaitApproval({
          tool: 'inloe_result_submit',
          level: 'T3',
          reason: '结果入库前需业务确认（条款清单影响资格性判断）',
        });
        const verdict = await promise;
        if (verdict.decision !== 'approve') {
          await ctx.setResult({ taskId: task.taskId, status: 'failed', errorCode: 'APPROVAL_REJECTED', summary: '审批未通过，结果未入库' });
          return;
        }
        ctx.emit('AGENT_STEP_ENDED', { step: 9, ok: true, approvalId });
      }

      ctx.emit('AGENT_STEP_STARTED', { step: 10, name: '结果回传', sessionId });
      await ctx.tool('inloe_result_submit', { taskId: task.taskId, result });
      ctx.emit('AGENT_STEP_ENDED', { step: 10, ok: true });

      await ctx.setResult(result);
    })().catch(async (err) => {
      ctx.emit('ERROR_RAISED', { code: err.code ?? 'AGENT_ERROR', message: err.message });
      try {
        await ctx.setResult({ taskId: ctx.task.taskId, status: 'failed', errorCode: err.code ?? 'AGENT_ERROR', summary: err.message });
      } catch (inner) {
        // 任务已进入终态（如被取消），迟到结果按设计丢弃
        ctx.emit('ERROR_RAISED', { code: 'RESULT_DISCARDED', message: inner.message });
      }
    });

    return { sessionId };
  }

  cancel(sessionId) {
    const s = this.sessions.get(sessionId);
    if (s) s.cancelled = true;
  }
}

export default MockRuntime;