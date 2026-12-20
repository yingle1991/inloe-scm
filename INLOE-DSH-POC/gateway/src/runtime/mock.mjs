/**
 * Mock Runtime：确定性模拟 DSH SDK 会话
 * 用途：在没有模型凭据的环境下，验证网关契约、状态机、事件流与审批回合。
 * 与 DshRuntime 实现同一接口（start / invokeTool / cancel），替换时业务侧零改动。
 */
import { randomUUID } from 'node:crypto';
import plugin from '../../../plugins/inloe-demo-plugin/src/index.mjs';
import { isBbmgTaskType } from '../profiles/bbmg.mjs';
import { isSolutionTaskType, solutionProfile } from '../profiles/solutions.mjs';

const MAX_ITEMS = 10;

function bbmgPayload(task) {
  const raw = task?.input?.requirements;
  if (raw && typeof raw === 'object') {
    return raw;
  }
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        return parsed;
      }
    } catch {
      // 非 JSON 载荷退回空参数
    }
  }
  return {};
}

function bbmgParameters(task) {
  const payload = bbmgPayload(task);
  return payload.parameters && typeof payload.parameters === 'object' ? payload.parameters : {};
}

function mockRubricItems(clauses, limit = 12) {
  const items = [];
  clauses.slice(0, limit).forEach((c, i) => {
    const title = String(c?.title ?? '').trim();
    const text = String(c?.text ?? title ?? '').trim();
    if (!text && !title) {
      return;
    }
    const match = `${text} ${title}`.match(/(\d+(?:\.\d+)?)\s*分/);
    const score = match ? Math.min(100, Number(match[1])) : 10;
    items.push({
      item_id: String(c?.clause_id ?? c?.clauseId ?? c?.code ?? `R${String(items.length + 1).padStart(2, '0')}`),
      name: (title || text).slice(0, 100),
      criteria: (text || title).slice(0, 600),
      kind: 'scoring',
      max_score: score,
      confidence: 0.9,
    });
  });
  return items;
}

function bbmgMockData(taskType, task) {
  const p = bbmgParameters(task);
  switch (taskType) {
    case 'bbmg-bid-page-ocr': {
      const blocks = Array.isArray(p.blocks) ? p.blocks : [];
      return {
        blocks: blocks
          .slice(0, 48)
          .map((b, i) => ({
            block_id: String(b?.block_id ?? b?.blockId ?? `ocr-${i + 1}`),
            page: b?.page ?? null,
            kind: b?.kind ?? 'paragraph',
            text: String(b?.text ?? '').slice(0, 300),
            confidence: 0.98,
          }))
          .filter((b) => b.text),
        page_flags: { mock: true, source_blocks: blocks.length },
      };
    }
    case 'bbmg-bid-outline': {
      const docs = Array.isArray(p.documents) ? p.documents : [];
      const sections = [];
      for (const doc of docs) {
        const blocks = Array.isArray(doc?.blocks) ? doc.blocks : [];
        for (const b of blocks) {
          if (sections.length >= 30) {
            break;
          }
          const text = String(b?.text ?? b?.title ?? '').trim();
          if (!text) {
            continue;
          }
          sections.push({
            section_id: `sec-${sections.length + 1}`,
            title: text.slice(0, 80),
            level: b?.kind === 'heading' || b?.kind === 'title' ? 1 : 2,
            block_id: b?.block_id ?? b?.blockId ?? null,
            document_id: doc?.document_id ?? doc?.documentId ?? null,
            page: b?.page ?? null,
          });
        }
      }
      if (!sections.length) {
        sections.push({
          section_id: 'sec-1',
          title: String(p.subject ?? '全文').slice(0, 60),
          level: 1,
          block_id: null,
          document_id: docs[0]?.document_id ?? docs[0]?.documentId ?? null,
        });
      }
      return { sections };
    }
    case 'bbmg-bid-classify': {
      const sections = Array.isArray(p.sections) ? p.sections : [];
      const samples = Array.isArray(p.samples) ? p.samples : [];
      const results = sections.slice(0, 40).map((s, i) => {
        const sid = String(s?.section_id ?? s?.sectionId ?? `sec-${i + 1}`);
        const related = samples
          .filter((x) => String(x?.section_id ?? x?.sectionId ?? '') === sid)
          .map((x) => String(x?.text ?? ''))
          .join(' ');
        const haystack = `${s?.title ?? s?.name ?? ''} ${related}`;
        const technical = /技术|方案|实施|服务|售后|培训|质量|进度|人员|设备|参数|响应|工艺|组织设计/.test(haystack);
        const commercial = /商务|报价|价格|资格|资质|财务|业绩|合同|付款|投标函|保证金|授权|清单/.test(haystack);
        const kind = technical && commercial ? '合订' : commercial ? '商务标' : '技术标';
        return {
          section_id: sid,
          kind,
          confidence: 0.82,
          reason: `mock 按章节标题与样例关键词判定为${kind}`,
        };
      });
      return { results };
    }
    case 'bbmg-bid-rubric-extract': {
      const clauses = Array.isArray(p.candidate_clauses) ? p.candidate_clauses : [];
      const gatesRaw = Array.isArray(p.candidate_gate_clauses) ? p.candidate_gate_clauses : [];
      return {
        items: mockRubricItems(clauses, 12),
        gate_clauses: gatesRaw
          .slice(0, 12)
          .map((g, i) => ({
            clause_id: String(g?.clause_id ?? g?.clauseId ?? `G${String(i + 1).padStart(2, '0')}`),
            text: String(g?.text ?? '').slice(0, 300),
            category: g?.category ?? 'qualification',
          }))
          .filter((g) => g.text),
      };
    }
    case 'bbmg-bid-rubric-draft': {
      const factors = Array.isArray(p.evaluation_factors)
        ? p.evaluation_factors
        : Array.isArray(p.candidate_clauses)
          ? p.candidate_clauses
          : [];
      const maxItems = Math.max(1, Math.min(10, Number(p.constraints?.max_items ?? 10) || 10));
      const items = mockRubricItems(factors, maxItems);
      if (!items.length) {
        items.push(
          { item_id: 'R01', name: '技术方案完整性', criteria: 'mock 兜底评分项：技术方案响应完整性（10 分）', kind: 'scoring', max_score: 10 },
          { item_id: 'R02', name: '商务报价与履约能力', criteria: 'mock 兜底评分项：商务报价与履约能力（10 分）', kind: 'scoring', max_score: 10 },
          { item_id: 'R03', name: '项目实施与服务保障', criteria: 'mock 兜底评分项：项目实施计划与售后服务（10 分）', kind: 'scoring', max_score: 10 },
        );
      }
      return { items };
    }
    case 'bbmg-bid-req-decompose': {
      const clauses = Array.isArray(p.candidate_clauses) ? p.candidate_clauses : [];
      const points = [];
      const seen = new Set();
      for (const c of clauses) {
        if (points.length >= 12) {
          break;
        }
        const text = String(c?.text ?? c?.title ?? '').trim().slice(0, 200);
        if (!text || seen.has(text)) {
          continue;
        }
        seen.add(text);
        points.push({
          point_id: `P${String(points.length + 1).padStart(2, '0')}`,
          text,
          category: 'scoring',
          source_clause_id: c?.clause_id ?? c?.clauseId ?? null,
        });
      }
      if (!points.length) {
        const rawText = String(p.requirements_text ?? p.summary ?? '');
        for (const line of rawText.split(/[\n；;。]/)) {
          const text = line.trim().slice(0, 200);
          if (text.length < 6 || points.length >= 8 || seen.has(text)) {
            continue;
          }
          seen.add(text);
          points.push({
            point_id: `P${String(points.length + 1).padStart(2, '0')}`,
            text,
            category: 'requirement',
          });
        }
      }
      if (!points.length) {
        points.push({
          point_id: 'P01',
          text: '按招标文件要求完整响应技术、商务与交付条款',
          category: 'requirement',
        });
      }
      return { points };
    }
    case 'bbmg-bid-gate-check': {
      const clauses = Array.isArray(p.clauses) ? p.clauses : [];
      const evidence = Array.isArray(p.evidence) ? p.evidence : [];
      const results = clauses.slice(0, 30).map((c, i) => {
        const cid = String(c?.clause_id ?? c?.clauseId ?? `G${String(i + 1).padStart(2, '0')}`);
        const hits = evidence.filter((e) => String(e?.clause_id ?? e?.clauseId ?? '') === cid);
        if (hits.length) {
          const ids = [...new Set(hits.map((e) => e?.block_id ?? e?.blockId).filter(Boolean))];
          return {
            clause_id: cid,
            verdict: 'pass',
            evidence_block_ids: ids,
            reason: `mock 检索到 ${hits.length} 条相关证据：${String(hits[0]?.text ?? '').slice(0, 80)}`,
            confidence: 0.85,
            needs_review: false,
          };
        }
        return {
          clause_id: cid,
          verdict: 'uncertain',
          evidence_block_ids: [],
          reason: 'mock 未检索到可核验证据，转人工确认',
          confidence: 0.4,
          needs_review: true,
        };
      });
      return { results };
    }
    case 'bbmg-bid-score-item': {
      const item = p.item && typeof p.item === 'object' ? p.item : {};
      const evidence = Array.isArray(p.evidence) ? p.evidence : [];
      const maxScore = Number(item.max_score ?? item.maxScore ?? 10) || 10;
      if (!evidence.length) {
        return {
          verdict: 'not_found',
          suggested_score: 0,
          reason: 'mock 未检索到与评分项对应的投标证据',
          missing: ['未找到对应章节或证明材料'],
          evidence_block_ids: [],
          quotes: [],
          confidence: 0.35,
          needs_review: true,
        };
      }
      const sorted = [...evidence].sort((a, b) => Number(b?.score ?? 0) - Number(a?.score ?? 0));
      const top = sorted[0];
      const topScore = Number(top?.score ?? 0);
      const met = topScore >= 2;
      const verdict = met ? 'met' : 'partial';
      const suggested = met ? maxScore : Math.round(maxScore * 0.5 * 10) / 10;
      const ids = sorted.map((e) => e?.block_id ?? e?.blockId).filter(Boolean);
      const quotes = sorted
        .slice(0, 2)
        .map((e) => String(e?.text ?? '').slice(0, 120))
        .filter(Boolean);
      return {
        verdict,
        suggested_score: suggested,
        reason: met
          ? `mock 命中高相关证据（相关度 ${topScore}）：${String(top?.text ?? '').slice(0, 80)}`
          : `mock 仅命中弱相关证据（相关度 ${topScore}），按部分满足给分`,
        missing: [],
        evidence_block_ids: ids,
        quotes,
        confidence: met ? 0.88 : 0.62,
        needs_review: !met,
      };
    }
    case 'bbmg-bid-evidence-verify': {
      const quotes = Array.isArray(p.quotes) ? p.quotes : [];
      const evidence = Array.isArray(p.evidence) ? p.evidence : [];
      if (quotes.length || evidence.length) {
        return {
          verdict: 'verified',
          verified_count: quotes.length,
          reason: `mock 引文已回指 ${evidence.length} 个证据块（${quotes.length} 条引文）`,
          confidence: 0.9,
        };
      }
      return {
        verdict: 'uncertain',
        verified_count: 0,
        reason: 'mock 缺少可核验的引文与证据块',
        confidence: 0.4,
      };
    }
    default:
      throw new Error(`未知 BBMG taskType: ${taskType}`);
  }
}

function solutionMockResult(task, profile, elapsedMs) {
  const raw = task.input?.requirements;
  const question = typeof raw === 'string'
    ? raw
    : raw && typeof raw === 'object'
      ? (raw.question ?? raw.message ?? JSON.stringify(raw))
      : '';
  const asked = String(question || profile.demoQuestions?.[0] || '').slice(0, 160);
  return {
    status: 'ok',
    data: {
      summary: `[本地 mock] ${profile.label} 已收到请求：${asked || '（未提供请求）'}`,
      decision: `已按「${profile.role}」方案返回演示结果（当前未接入真实模型与知识检索）`,
      next_steps: profile.workflow.steps.slice(0, 3).map((step) => step.name),
      risk_notes: [profile.riskBoundary || '当前为本地 mock 结果，不构成正式业务意见。'],
      citations: profile.knowledgeDocs.slice(0, 3).map((doc) => doc.title),
    },
    issues: [],
    generatedBy: { runtime: 'mock', model: '—' },
    elapsedMs,
  };
}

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

      if (isSolutionTaskType(task.taskType)) {
        // 行业方案数字员工同样走统一结果信封；mock 返回最小合法 data，用于无模型凭据时联调
        const profile = solutionProfile(task.taskType);
        ctx.emit('AGENT_STEP_STARTED', { step: 1, name: '加载方案与知识库', sessionId });
        await wait(this.stepDelayMs);
        ctx.emit('AGENT_STEP_ENDED', { step: 1, ok: true });
        ctx.emit('AGENT_STEP_STARTED', { step: 2, name: '生成方案回复', sessionId });
        await wait(this.stepDelayMs);
        ctx.emit('AGENT_STEP_ENDED', { step: 2, ok: true });
        await ctx.setResult(solutionMockResult(task, profile, Date.now() - t0));
        return;
      }

      if (isBbmgTaskType(task.taskType)) {
        // BBMG 九个环节走统一结果信封；mock 返回最小合法 data，用于无模型凭据时联调整条链路
        ctx.emit('AGENT_STEP_STARTED', { step: 1, name: '解析工作流载荷', sessionId });
        await wait(this.stepDelayMs);
        ctx.emit('AGENT_STEP_ENDED', { step: 1, ok: true });
        await ctx.setResult({
          status: 'ok',
          data: bbmgMockData(task.taskType, task),
          issues: [],
          generatedBy: { runtime: 'mock', model: '—' },
          elapsedMs: Date.now() - t0,
        });
        return;
      }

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