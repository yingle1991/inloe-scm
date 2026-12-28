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

function normalizeLogicSeverity(value) {
  const s = text(value, 40).toLowerCase();
  if (/致命|阻断|critical|fatal/.test(s)) return '🔴致命';
  if (/严重|高|high|major/.test(s)) return '🟠严重';
  if (/建议|提示|低|low|minor|suggest/.test(s)) return '🟢建议';
  return '🟡一般';
}

function normalizeLogicEvidence(item) {
  const raw = item.evidence ?? item.evidences ?? item.evidenceList ?? item.sources;
  const list = Array.isArray(raw) ? raw : raw ? [raw] : [];
  return list
    .map((entry) => {
      const e = asObject(entry);
      const page = e.page ?? e.pageNo;
      return {
        section: text(e.section ?? e.clause ?? e.chapter ?? e.location, 80),
        page: page == null ? '' : text(page, 20),
        quote: text(e.quote ?? e.content ?? e.text ?? e.snippet, MAX_SHORT),
      };
    })
    .filter(hasEvidence)
    .slice(0, 4);
}

function normalizeLogicIssues(source) {
  const raw = source.logicIssues
    ?? source.generalLogicIssues
    ?? source.logicFindings
    ?? asObject(source.checklist).logicIssues;
  const seen = new Set();
  const issues = [];
  for (const entry of asList(raw)) {
    const item = asObject(entry);
    const title = text(item.title ?? item.summary ?? item.name, 80);
    const description = text(item.description ?? item.detail ?? item.content ?? item.note, MAX_SHORT);
    if (!title && !description) continue;
    const type = text(item.type ?? item.category, 40) || '其他';
    const key = title || description;
    if (seen.has(key)) continue;
    seen.add(key);
    issues.push({
      id: text(item.id, 20) || `L${issues.length + 1}`,
      type,
      severity: normalizeLogicSeverity(item.severity ?? item.level),
      title: title || description,
      description: description || title,
      basis: text(item.basis ?? item.reason ?? item.rule, MAX_SHORT),
      suggestion: text(item.suggestion ?? item.advice ?? item.fix, MAX_SHORT),
      evidence: normalizeLogicEvidence(item),
    });
    if (issues.length >= 40) break;
  }
  return issues;
}

function checklistVerdict(value) {
  const s = text(value, 20).toLowerCase();
  if (['hit', '命中', 'covered', '已覆盖', '符合'].includes(s)) return 'hit';
  if (['miss', 'missed', 'missing', '未命中', '未覆盖', '不符合'].includes(s)) return 'miss';
  if (['na', 'n/a', 'not-applicable', '不适用', '无适用'].includes(s)) return 'na';
  if (['unjudged', '未判定', '待人工复核', '无法判断', '存疑'].includes(s)) return 'unjudged';
  return null;
}

function extractItemIds(value) {
  const ids = [];
  const push = (raw) => {
    const id = text(raw, 26);
    if (id) ids.push(id);
  };
  for (const entry of asList(value)) {
    if (typeof entry === 'string') {
      entry.split(/[,\s，、;；]+/).forEach(push);
    } else {
      const item = asObject(entry);
      push(item.itemId ?? item.id);
    }
  }
  return ids;
}

function normalizeTenderProfile(source) {
  const raw = asObject(source.tenderProfile ?? source.tenderInfo ?? asObject(source.checklist).tenderProfile);
  if (!Object.keys(raw).length) return null;
  const profile = {
    tenderType: text(raw.tenderType ?? raw.bidType ?? raw.procurementMethod, 40),
    procurementCategory: text(raw.procurementCategory ?? raw.category, 20),
    evaluationMethod: text(raw.evaluationMethod ?? raw.reviewMethod, 40),
    projectName: text(raw.projectName ?? raw.project, 120),
    budget: text(raw.budget ?? raw.budgetAmount, 60),
    matchingBasis: text(raw.matchingBasis ?? raw.basis, 240),
  };
  return Object.values(profile).some(Boolean) ? profile : null;
}

const METHOD_SPECIFIC_ITEMS = [
  { pattern: /单一来源.*适用情形/, methods: ['single_source'] },
  { pattern: /直接采购.*适用情形/, methods: ['direct'] },
  { pattern: /竞争性谈判.*适用情形/, methods: ['negotiation'] },
  { pattern: /询比价.*竞价.*条件/, methods: ['inquiry'] },
];

function procurementMethodsOf(profile) {
  const tenderType = text(profile?.tenderType, 80);
  const type = tenderType || text(profile?.matchingBasis, 240).split(/[；;。]/)[0];
  if (!type) return null;
  const methods = new Set();
  if (/公开招标|邀请招标/.test(type)) methods.add('tender');
  if (/单一来源/.test(type)) methods.add('single_source');
  if (/直接采购/.test(type)) methods.add('direct');
  if (/竞争性谈判|竞争性磋商|谈判|磋商/.test(type)) methods.add('negotiation');
  if (/询比价|询价|竞价/.test(type)) methods.add('inquiry');
  return methods.size ? methods : null;
}

function skipMethodSpecificMismatches(snapshotItems, judged, skippedIds, profile) {
  const methods = procurementMethodsOf(profile);
  if (!methods) return;
  for (const item of snapshotItems) {
    const rule = METHOD_SPECIFIC_ITEMS.find((r) => r.pattern.test(text(item.content, MAX_TEXT)));
    if (!rule || rule.methods.some((method) => methods.has(method))) continue;
    judged.delete(item.itemId);
    skippedIds.add(item.itemId);
  }
}

/**
 * 清单覆盖率：以任务下发快照为全集；模型明确跳过的无关项不参与判定，
 * 相关项中未输出/未知 ID 一律计入 unjudged，不因模型漏输出而抬高覆盖率。
 * 发布前检查（defaultMiss）采用异常项显式输出口径：未列入 skipped 与 findings
 * 的相关项视为已核验且未发现，避免 113 条清单因模型漏枚举产生大量假未判定。
 */
function normalizeChecklist(source, snapshot, { defaultMiss = false } = {}) {
  const snapshotItems = Array.isArray(snapshot?.items) ? snapshot.items : [];
  if (!snapshotItems.length) return null;
  const itemMap = new Map(snapshotItems.map((item) => [item.itemId, item]));
  const raw = source.checklistFindings
    ?? asObject(source.checklist).findings
    ?? source.checklistItems;
  const skippedIds = new Set(extractItemIds(
    source.skippedItemIds ?? asObject(source.checklist).skippedItemIds,
  ).filter((id) => itemMap.has(id)));
  const missIds = extractItemIds(
    source.missItemIds ?? asObject(source.checklist).missItemIds,
  ).filter((id) => itemMap.has(id));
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
  for (const entry of asList(source.violations ?? asObject(source.checklist).violations)) {
    const item = asObject(entry);
    const itemId = text(item.itemId ?? item.id, 26);
    if (!itemMap.has(itemId)) continue;
    judged.set(itemId, {
      verdict: 'hit',
      note: text(item.note ?? item.reason ?? item.fact, MAX_SHORT),
      evidence: evidenceOf(item),
    });
  }
  for (const entry of asList(source.unjudged ?? asObject(source.checklist).unjudged)) {
    const item = typeof entry === 'string' ? { itemId: entry } : asObject(entry);
    const itemId = text(item.itemId ?? item.id, 26);
    if (!itemMap.has(itemId) || judged.has(itemId)) continue;
    judged.set(itemId, {
      verdict: 'unjudged',
      note: text(item.note ?? item.reason, MAX_SHORT),
      evidence: { section: '', page: '', quote: '' },
    });
  }
  for (const itemId of missIds) {
    if (!judged.has(itemId)) {
      judged.set(itemId, { verdict: 'miss', note: '', evidence: { section: '', page: '', quote: '' } });
    }
  }
  const tenderProfile = normalizeTenderProfile(source);
  skipMethodSpecificMismatches(snapshotItems, judged, skippedIds, tenderProfile);
  const matchedItems = [];
  const skippedItems = [];
  for (const item of snapshotItems) {
    if (skippedIds.has(item.itemId) && !judged.has(item.itemId)) {
      skippedItems.push(item);
    } else {
      matchedItems.push(item);
    }
  }
  const findings = matchedItems.map((item) => {
    const found = judged.get(item.itemId);
    return {
      itemId: item.itemId,
      group: text(item.group, 64),
      clause: text(item.clause, 64),
      content: text(item.content, MAX_TEXT),
      consequence: text(item.consequence, 128),
      verdict: found?.verdict ?? (defaultMiss ? 'miss' : 'unjudged'),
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
    sourceTotal: snapshotItems.length,
    skipped: skippedItems.length,
    skippedItemIds: skippedItems.map((item) => item.itemId),
    covered,
    missed,
    notApplicable,
    unjudged,
    coverageRate,
    threshold: DEFAULT_COVERAGE_THRESHOLD,
    needsManualReview: coverageRate < DEFAULT_COVERAGE_THRESHOLD,
    tenderProfile,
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
  let logicIssues = failed ? [] : normalizeLogicIssues(source);
  let checklist = failed
    ? null
    : normalizeChecklist(source, task?.input?.checklist, {
        defaultMiss: task?.taskType === 'BID_TENDER_CHECK',
      });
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
    logicIssues,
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
