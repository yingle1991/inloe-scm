/**
 * Mock Runtime：确定性模拟 DSH SDK 会话
 * 用途：在没有模型凭据的环境下，验证网关契约、状态机、事件流与审批回合。
 * 与 DshRuntime 实现同一接口（start / invokeTool / cancel），替换时业务侧零改动。
 */
import { randomUUID } from 'node:crypto';
import plugin from '../../../plugins/inloe-demo-plugin/src/index.mjs';

const MAX_ITEMS = 10;

function evidence(block) {
  return {
    section: block.clause ?? '',
    page: block.page == null ? '' : String(block.page),
    quote: block.text.slice(0, 120),
  };
}

function matches(blocks, pattern, limit = MAX_ITEMS) {
  return blocks.filter((b) => pattern.test(b.text)).slice(0, limit);
}

function firstLine(lines, pattern) {
  const line = lines.find((l) => pattern.test(l));
  return line
    ? line
        .replace(pattern, '')
        .replace(/^[\s\d.、一二三四五六七八九十]+/, '')
        .replace(/^[：:\s]+/, '')
        .trim()
    : '';
}

function maxScoreOf(value) {
  const scores = [...value.matchAll(/(\d+(?:\.\d+)?)\s*分/g)].map((m) => Number(m[1]));
  return scores.length ? Math.max(...scores) : null;
}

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

      if (task.taskType === 'bid-ask') {
        const question = typeof task.input?.requirements === 'string' ? task.input.requirements : '';
        ctx.emit('AGENT_STEP_STARTED', { step: 1, name: '理解问题', sessionId });
        await wait(this.stepDelayMs);
        ctx.emit('AGENT_STEP_ENDED', { step: 1, ok: true });
        ctx.emit('AGENT_STEP_STARTED', { step: 2, name: '生成回答', sessionId });
        await wait(this.stepDelayMs);
        ctx.emit('AGENT_STEP_ENDED', { step: 2, ok: true });
        await ctx.setResult({
          schemaVersion: 'bid-ask/1.0',
          taskId: task.taskId,
          status: 'succeeded',
          answer: `[本地 mock] 已收到问题：「${question.slice(0, 200)}」。当前未接入真实模型与数仓问数工具，这条回复只用于验证页面链路；配置模型服务商后会返回带引用的真实答案。`,
          citations: [],
          limits: ['mock 运行时未查询数仓，答案不代表真实业务数据'],
          dataMeta: { source: 'mock', asOf: null },
          usedTools: [],
          generatedBy: { runtime: 'mock', model: '—' },
          elapsedMs: Date.now() - t0,
        });
        return;
      }

      ctx.emit('AGENT_STEP_STARTED', { step: 1, name: '准备上下文', sessionId });
      await wait(this.stepDelayMs);
      ctx.emit('AGENT_STEP_STARTED', { step: 2, name: '确认项目上下文', sessionId });
      const project = await ctx.tool('inloe_project_query', { projectId: task.projectId });
      ctx.emit('AGENT_STEP_ENDED', { step: 2, ok: true });

      ctx.emit('AGENT_STEP_STARTED', { step: 3, name: '解析招标文件', sessionId });
      const parsed = await ctx.tool('inloe_document_parse', { fileId, projectId: task.projectId });
      const rawBlocks = parsed.blocks ?? [];
      const blocks = [];
      for (const block of rawBlocks) {
        if (/^[（(]?\s*\d+(?:\.\d+)?\s*分\s*[）)]?$/.test(block.text) && blocks.length) {
          const prev = blocks[blocks.length - 1];
          prev.text = `${prev.text}${block.text}`;
        } else {
          blocks.push({ ...block });
        }
      }
      const lines = blocks.map((b) => b.text);
      const qualificationBlocks = matches(
        blocks,
        /资格|资质|须具备|须提供|未被列入|不接受联合体|业绩|注册建造师|营业执照|黑名单/,
      );
      const riskBlocks = matches(blocks, /废标|无效投标|否决|不接受|不得|取消中标|黑名单/);
      const termBlocks = matches(blocks, /保证金|付款|支付|质保|保修|工期|合同|发票/);
      const scoringBlocks = blocks
        .filter((b) => /评分|分值|满分|得分/.test(b.text) && /\d+(?:\.\d+)?\s*分/.test(b.text))
        .filter((b) => !/评标方式|评标办法|总分|汇总|评分表|详细评审|最高|最低/.test(b.text))
        .filter((b) => b.text.length <= 200)
        .slice(0, MAX_ITEMS);
      const clarificationBlocks = matches(
        blocks,
        /待确认|待估算|未明确|另行|具体时长|\[.*\]|____/,
        5,
      );
      const allText = lines.join('\n');
      const totalLine = lines.find((l) => /总分\s*\d+/.test(l));
      let totalScore = totalLine ? maxScoreOf(totalLine) : null;
      if (totalScore == null) {
        const parts = new Map();
        for (const match of allText.matchAll(/(技术标|商务标|价格分|报价分)[^。\n]{0,20}?满分\s*(\d+(?:\.\d+)?)\s*分/g)) {
          parts.set(match[1], Number(match[2]));
        }
        totalScore = parts.size ? [...parts.values()].reduce((sum, n) => sum + n, 0) : null;
      }
      const priceWeight =
        maxScoreOf(lines.find((l) => /价格分|报价分/.test(l)) ?? '') ??
        maxScoreOf(lines.find((l) => /商务标满分|商务部分/.test(l)) ?? '');
      const scoringMethod = /综合评分法/.test(allText) ? '综合评分法' : '综合评分法（mock 抽取）';
      const qualifications = qualificationBlocks.map((b, i) => ({
        id: `Q${i + 1}`,
        category: /资质/.test(b.text) ? '资质' : /业绩/.test(b.text) ? '业绩' : /建造师|人员/.test(b.text) ? '人员' : '资格',
        requirement: b.text.slice(0, 300),
        mandatory: true,
        disqualifying: /废标|无效|不接受|不得|取消/.test(b.text),
        evidence: evidence(b),
        confidence: 0.6,
      }));
      const scoring = {
        method: scoringMethod,
        totalScore,
        priceWeight,
        items: scoringBlocks.map((b) => ({
          category: /技术/.test(b.text) ? '技术标' : /商务|报价/.test(b.text) ? '商务标' : '评分项',
          item: b.text.slice(0, 40),
          maxScore: maxScoreOf(b.text),
          criteria: b.text.slice(0, 300),
          evidence: evidence(b),
          confidence: 0.5,
        })),
      };
      const risks = riskBlocks.map((b) => ({
        type: /废标|无效|否决/.test(b.text) ? '废标' : '合规',
        description: b.text.slice(0, 300),
        consequence: /废标|无效|否决/.test(b.text) ? '可能被认定为废标或无效投标' : '需在投标文件中响应',
        evidence: evidence(b),
        confidence: 0.6,
      }));
      const keyTerms = termBlocks.map((b) => ({
        term: b.text.slice(0, 20),
        value: b.text.slice(0, 300),
        evidence: evidence(b),
      }));
      const clarifications = clarificationBlocks.map((b) => ({
        question: b.text.slice(0, 200),
        reason: '原文含待确认或占位信息，需要招标人澄清',
        evidence: evidence(b),
      }));

      ctx.emit('AGENT_STEP_ENDED', { step: 3, ok: true, blockCount: parsed.blockCount });

      const result = {
        taskId: task.taskId,
        agentProfile: task.agentProfile,
        status: 'succeeded',
        summary: `解析 ${parsed.pageCount} 页、${parsed.blockCount} 个文本块：资格条件 ${qualifications.length} 条、评分项 ${scoring.items.length} 条、风险 ${risks.length} 条`,
        overview: {
          projectName: firstLine(lines, /项目名称/) || project.name,
          tenderer: firstLine(lines, /采\s*购\s*人|招\s*标\s*人|招标单位/) || '',
          budget: firstLine(lines, /项目预算/) || '',
          controlPrice: firstLine(lines, /最高投标限价|招标控制价|控费率/) || '',
          locations: firstLine(lines, /项目地点/) || '',
          scope: firstLine(lines, /采购范围|招标范围/) || '',
          duration: firstLine(lines, /计划工期|工期|服务期/) || '',
          bidDeadline: firstLine(lines, /投标截止时间|报价截止/) || '',
          bidBond: firstLine(lines, /投标保证金/) || '',
          paymentTerms: firstLine(lines, /付款方式|支付条款/) || '',
        },
        qualifications,
        scoring,
        keyTerms,
        risks,
        clarifications,
        generatedBy: { runtime: 'mock', model: 'deepseek-chat(占位)', template: 'bid-review@v2' },
        elapsedMs: Date.now() - t0,
      };

      if (state.cancelled) return;

      // T3 写入统一走审批入口：approvalRequired=false 时由网关自动放行并留痕，
      // true 时等待人工审批；不可绕过审批直接调用工具
      {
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