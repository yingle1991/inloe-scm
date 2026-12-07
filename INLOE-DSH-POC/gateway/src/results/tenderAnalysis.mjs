/**
 * 招标文件解析结果契约（tender-analysis/v1.1）。
 *
 * 模型输出不可信：进入仓储前统一裁剪、补默认值、收敛置信度与证据字段，
 * 保证工作台与导出拿到稳定结构；旧版 clauses 结果映射为资格条件。
 * v1.1 增加 checklist 覆盖率块（附加字段，旧调用方可忽略）。
 */

import {
  annotateEvidence,
  applyEvidencePass,
  createVerifier,
  mergeClarification,
  mergeKeyTerm,
  mergeQualification,
  mergeRisk,
  mergeScoringItem,
} from './evidence.mjs';

export const TENDER_SCHEMA_VERSION = 'tender-analysis/v1.1';
export const DEFAULT_COVERAGE_THRESHOLD = 0.9;

const MAX_ITEMS = 120;
const MAX_TEXT = 2000;
const MAX_QUOTE = 600;
const MAX_SHORT = 300;

const CONFIDENCE = new Map([
  ['已核验', 0.95],
  ['高可信', 0.85],
  ['高', 0.85],
  ['待人工确认', 0.6],
  ['中', 0.6],
  ['存疑', 0.4],
  ['低', 0.3],
  ['无法核验', 0.1],
]);

function asObject(value) {
  return value && typeof value === 'object' && !Array.isArray(value) ? value : {};
}

function asList(value) {
  if (Array.isArray(value)) return value;
  if (value == null || value === '') return [];
  if (typeof value === 'object' && Array.isArray(value.items)) return value.items;
  return [value];
}

function text(value, max = MAX_TEXT) {
  if (value == null) return '';
  if (typeof value === 'object') return '';
  return String(value)
    .replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, '')
    .trim()
    .slice(0, max);
}

function number(value) {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value !== 'string') return null;
  const match = value.replace(/,/g, '').match(/-?\d+(?:\.\d+)?/);
  return match ? Number(match[0]) : null;
}

function bool(value, fallback = null) {
  if (typeof value === 'boolean') return value;
  if (typeof value === 'number') return value !== 0;
  const s = text(value, 20).toLowerCase();
  if (['true', 'yes', '1', '是', '必须', '强制'].includes(s)) return true;
  if (['false', 'no', '0', '否', '非', '不属于'].includes(s)) return false;
  return fallback;
}

function confidence(value) {
  const n = number(value);
  if (n != null) {
    if (n > 1 && n <= 100) return Math.round(n) / 100;
    return Math.max(0, Math.min(1, n));
  }
  const s = text(value, 20);
  return s && CONFIDENCE.has(s) ? CONFIDENCE.get(s) : null;
}

function evidenceOf(raw) {
  const item = asObject(raw);
  const e = asObject(item.evidence);
  const source = Object.keys(e).length ? e : item;
  const page = source.page ?? item.page;
  return {
    section: text(source.section ?? source.clause ?? item.clause, 80),
    page: page == null ? '' : text(page, 20),
    quote: text(source.quote ?? source.content ?? source.text ?? item.content ?? item.text, MAX_QUOTE),
  };
}

function hasEvidence(e) {
  return Boolean(e.section || e.page || e.quote);
}

function normalizeOverview(raw) {
  const source = asObject(raw.overview ?? raw.projectOverview ?? raw.document);
  const locations = asList(source.locations ?? source.location)
    .map((v) => text(v, MAX_SHORT))
    .filter(Boolean);
  return {
    projectName: text(source.projectName ?? source.name ?? source.title, MAX_SHORT),
    tenderer: text(source.tenderer ?? source.purchaser ?? source.owner, MAX_SHORT),
    budget: text(source.budget ?? source.projectBudget, MAX_SHORT),
    controlPrice: text(source.controlPrice ?? source.maxPrice ?? source.ceilingPrice, MAX_SHORT),
    locations: locations.join('；'),
    scope: text(source.scope ?? source.purchaseScope, MAX_TEXT),
    duration: text(source.duration ?? source.servicePeriod ?? source.period, MAX_SHORT),
    bidDeadline: text(source.bidDeadline ?? source.deadline, MAX_SHORT),
    bidBond: text(source.bidBond ?? source.deposit, MAX_SHORT),
    paymentTerms: text(source.paymentTerms ?? source.payment, MAX_TEXT),
  };
}

function normalizeQualifications(raw) {
  const source = raw.qualifications ?? raw.qualificationRequirements ?? raw.qualification;
  const legacy = source == null ? asList(raw.clauses) : [];
  const list = source == null ? [] : asList(source);
  const items = (list.length ? list : legacy)
    .map((entry, index) => {
      const item = asObject(entry);
      const qualified = source == null && legacy.length > 0;
      const requirement = text(
        item.requirement ?? item.condition ?? item.content ?? item.text,
        MAX_TEXT,
      );
      const evidence = evidenceOf(item);
      if (!requirement && !hasEvidence(evidence)) return null;
      return {
        id: text(item.id, 20) || `Q${index + 1}`,
        category: text(item.category ?? item.type, 40) || '资格',
        requirement: requirement || evidence.quote,
        mandatory: bool(item.mandatory ?? item.required, qualified ? true : null),
        disqualifying: bool(item.disqualifying ?? item.veto ?? item.fatal, false),
        evidence,
        confidence: confidence(item.confidence),
      };
    })
    .filter(Boolean)
    .slice(0, MAX_ITEMS);
  return items;
}

function normalizeScoring(raw) {
  const source = asObject(raw.scoring ?? raw.evaluation ?? raw.score);
  const rawItems = Array.isArray(raw.scoring) ? raw.scoring : source.items;
  const items = asList(rawItems)
    .map((entry) => {
      const item = asObject(entry);
      const name = text(item.item ?? item.name ?? item.subject, MAX_SHORT);
      const criteria = text(item.criteria ?? item.standard ?? item.description, MAX_TEXT);
      const maxScore = number(item.maxScore ?? item.score ?? item.points);
      if (!name && !criteria && maxScore == null) return null;
      return {
        category: text(item.category ?? item.part, 40),
        item: name || criteria,
        maxScore: maxScore == null ? null : Math.max(0, Math.min(1000, maxScore)),
        criteria,
        evidence: evidenceOf(item),
        confidence: confidence(item.confidence),
      };
    })
    .filter(Boolean)
    .slice(0, MAX_ITEMS);
  return {
    method: text(source.method ?? source.evaluationMethod, MAX_SHORT),
    totalScore: number(source.totalScore ?? source.total ?? source.fullScore),
    priceWeight: number(source.priceWeight ?? source.priceScore),
    items,
  };
}

function normalizeKeyTerms(raw) {
  const source = raw.keyTerms ?? raw.commercial ?? raw.commercialTerms;
  return asList(source)
    .map((entry) => {
      const item = asObject(entry);
      const term = text(item.term ?? item.name ?? item.clause, MAX_SHORT);
      const value = text(item.value ?? item.content ?? item.text, MAX_TEXT);
      if (!term && !value) return null;
      return { term: term || '关键条款', value, evidence: evidenceOf(item) };
    })
    .filter(Boolean)
    .slice(0, MAX_ITEMS);
}

function normalizeRisks(raw) {
  const source = raw.risks ?? raw.complianceRisks ?? raw.riskClauses;
  return asList(source)
    .map((entry) => {
      const item = asObject(entry);
      const description = text(item.description ?? item.risk ?? item.content, MAX_TEXT);
      if (!description) return null;
      return {
        type: text(item.type ?? item.category, 40) || '合规',
        description,
        consequence: text(item.consequence ?? item.impact, MAX_TEXT),
        checklistItemId: text(item.checklistItemId ?? item.itemId, 26),
        evidence: evidenceOf(item),
        confidence: confidence(item.confidence),
      };
    })
    .filter(Boolean)
    .slice(0, MAX_ITEMS);
}

function normalizeClarifications(raw) {
  const source = raw.clarifications ?? raw.questions ?? raw.followUps;
  return asList(source)
    .map((entry) => {
      const item = asObject(entry);
      const question = text(item.question ?? item.content ?? item.text, MAX_TEXT);
      if (!question) return null;
      return {
        question,
        reason: text(item.reason ?? item.impact ?? item.why, MAX_TEXT),
        evidence: evidenceOf(item),
      };
    })
    .filter(Boolean)
    .slice(0, MAX_ITEMS);
}

function checklistVerdict(value) {
  const s = text(value, 20).toLowerCase();
  if (['hit', '命中', 'covered', '已覆盖', '符合'].includes(s)) return 'hit';
  if (['miss', 'missed', 'missing', '未命中', '未覆盖', '不符合'].includes(s)) return 'miss';
  if (['na', 'n/a', 'not-applicable', '不适用', '无适用'].includes(s)) return 'na';
  return null;
}

/**
 * 清单覆盖率：以任务下发快照为全集，模型未判定/未知 ID 一律计入 unjudged，
 * 不因模型漏输出而抬高覆盖率。
 */
function normalizeChecklist(source, snapshot) {
  const snapshotItems = Array.isArray(snapshot?.items) ? snapshot.items : [];
  if (!snapshotItems.length) return null;
  const itemMap = new Map(snapshotItems.map((item) => [item.itemId, item]));
  const raw = source.checklistFindings
    ?? asObject(source.checklist).findings
    ?? source.checklistItems;
  const judged = new Map();
  for (const entry of asList(raw)) {
    const item = asObject(entry);
    const itemId = text(item.itemId ?? item.id, 26);
    const verdict = checklistVerdict(item.verdict ?? item.result);
    if (!itemMap.has(itemId) || !verdict) continue;
    judged.set(itemId, {
      verdict,
      note: text(item.note ?? item.reason, MAX_SHORT),
      evidence: evidenceOf(item),
    });
  }
  const findings = snapshotItems.map((item) => {
    const found = judged.get(item.itemId);
    return {
      itemId: item.itemId,
      group: text(item.group, 64),
      clause: text(item.clause, 64),
      content: text(item.content, MAX_TEXT),
      consequence: text(item.consequence, 128),
      verdict: found?.verdict ?? 'unjudged',
      note: found?.note ?? '',
      evidence: found?.evidence ?? { section: '', page: '', quote: '' },
    };
  });
  const total = findings.length;
  const covered = findings.filter((f) => f.verdict === 'hit').length;
  const missed = findings.filter((f) => f.verdict === 'miss').length;
  const notApplicable = findings.filter((f) => f.verdict === 'na').length;
  const unjudged = total - covered - missed - notApplicable;
  const coverageRate = total === 0 ? 0 : Math.round((covered / total) * 1000) / 1000;
  return {
    profileId: text(snapshot.profileId, 26),
    version: number(snapshot.version),
    total,
    covered,
    missed,
    notApplicable,
    unjudged,
    coverageRate,
    threshold: DEFAULT_COVERAGE_THRESHOLD,
    needsManualReview: coverageRate < DEFAULT_COVERAGE_THRESHOLD,
    findings,
  };
}

function fallbackSummary(qualifications, scoring, risks, clarifications) {
  const parts = [
    `资格条件 ${qualifications.length} 条`,
    `评分项 ${scoring.items.length} 条`,
    `风险 ${risks.length} 条`,
  ];
  if (clarifications.length) parts.push(`待澄清 ${clarifications.length} 条`);
  return `解析完成：${parts.join('，')}`;
}

/**
 * 去重 + 证据核验。sourceText 缺失（文件已删/读取失败）时只去重，不标记核验结果，
 * 避免把“无法校验”误报成“证据不实”。
 */
function applyQuality(sections, checklist, sourceText) {
  const verifier = createVerifier(sourceText);
  const duplicatesRemoved = {};
  const evidence = { total: 0, verified: 0, unverified: 0, recovered: 0 };
  const run = (list, options, key) => {
    const passed = applyEvidencePass(list, { ...options, verifier });
    duplicatesRemoved[key] = passed.removed;
    if (passed.checked) {
      for (const field of ['total', 'verified', 'unverified', 'recovered']) {
        evidence[field] += passed.stats[field];
      }
    }
    return passed.items;
  };

  const qualifications = run(
    sections.qualifications,
    {
      keyOf: (q) => q.requirement || q.evidence?.quote,
      merge: mergeQualification,
      fallbackOf: (q) => [q.requirement],
    },
    'qualifications',
  );
  const scoringItems = run(
    sections.scoring.items,
    {
      keyOf: (s) => s.item || s.criteria,
      merge: mergeScoringItem,
      fallbackOf: (s) => [s.item, s.criteria],
    },
    'scoring',
  );
  const keyTerms = run(
    sections.keyTerms,
    {
      keyOf: (k) => k.term,
      merge: mergeKeyTerm,
      fallbackOf: (k) => [k.value, k.term],
      withConfidence: false,
    },
    'keyTerms',
  );
  const risks = run(
    sections.risks,
    {
      keyOf: (r) => r.description,
      merge: mergeRisk,
      fallbackOf: (r) => [r.description, r.consequence],
    },
    'risks',
  );
  const clarifications = run(
    sections.clarifications,
    {
      keyOf: (c) => c.question,
      merge: mergeClarification,
      fallbackOf: (c) => [c.question, c.reason],
      withConfidence: false,
    },
    'clarifications',
  );

  if (checklist && verifier.enabled) {
    checklist.findings = checklist.findings.map((finding) => {
      if (finding.verdict === 'unjudged') return finding;
      const annotated = annotateEvidence(verifier, finding.evidence, [finding.note]);
      evidence.total += 1;
      if (annotated.verified) evidence.verified += 1;
      else evidence.unverified += 1;
      if (annotated.recovered) evidence.recovered += 1;
      return { ...finding, evidence: annotated.evidence };
    });
  }

  return {
    sections: {
      qualifications,
      scoring: { ...sections.scoring, items: scoringItems },
      keyTerms,
      risks,
      clarifications,
    },
    checklist,
    quality: {
      sourceChecked: verifier.enabled,
      duplicatesRemoved,
      ...(verifier.enabled ? { evidence } : {}),
    },
  };
}

export function normalizeTenderAnalysis(raw, { task, sourceText } = {}) {
  if (typeof raw === 'string') raw = { status: 'succeeded', summary: raw };
  const source = asObject(raw);
  const failed = text(source.status, 20).toLowerCase() === 'failed';
  const overview = normalizeOverview(source);
  let qualifications = failed ? [] : normalizeQualifications(source);
  let scoring = failed ? normalizeScoring({}) : normalizeScoring(source);
  let keyTerms = failed ? [] : normalizeKeyTerms(source);
  let risks = failed ? [] : normalizeRisks(source);
  let clarifications = failed ? [] : normalizeClarifications(source);
  let checklist = failed ? null : normalizeChecklist(source, task?.input?.checklist);
  let quality = null;

  if (!failed) {
    const applied = applyQuality(
      { qualifications, scoring, keyTerms, risks, clarifications },
      checklist,
      typeof sourceText === 'string' ? sourceText : '',
    );
    ({ qualifications, scoring, keyTerms, risks, clarifications } = applied.sections);
    checklist = applied.checklist;
    quality = applied.quality;
  }
  const generatedBy = asObject(source.generatedBy);
  const meta = asObject(source.meta);
  return {
    schemaVersion: TENDER_SCHEMA_VERSION,
    status: failed ? 'failed' : 'succeeded',
    summary:
      text(source.summary, MAX_TEXT) ||
      (failed ? text(source.errorCode, 80) || '解析失败' : fallbackSummary(qualifications, scoring, risks, clarifications)),
    errorCode: text(source.errorCode, 80),
    overview,
    qualifications,
    scoring,
    keyTerms,
    risks,
    clarifications,
    checklist,
    quality,
    promptVersion: text(source.promptVersion ?? meta.promptVersion, 40),
    generatedBy: {
      runtime: text(generatedBy.runtime ?? meta.runtime, 40),
      model: text(generatedBy.model ?? meta.model, 80),
      provider: text(generatedBy.provider ?? meta.provider, 80),
      template: text(generatedBy.template ?? meta.template, 80),
    },
    elapsedMs: number(source.elapsedMs ?? meta.elapsedMs),
    taskId: text(source.taskId, 80) || (task?.taskId ?? ''),
    agentProfile: text(source.agentProfile, 40) || (task?.agentProfile ?? ''),
  };
}

/** 从模型最后一条文本中提取 JSON（工具调用失败时的兜底）。 */
export function parseAnalysisJson(rawText) {
  const value = text(rawText, 2_000_000);
  if (!value) return null;
  const fenced = value.match(/```(?:json)?\s*([\s\S]*?)```/i);
  const candidate = fenced ? fenced[1] : value;
  const start = candidate.indexOf('{');
  const end = candidate.lastIndexOf('}');
  if (start < 0 || end <= start) return null;
  try {
    return JSON.parse(candidate.slice(start, end + 1));
  } catch {
    return null;
  }
}
