/**
 * 证据校验与条目去重。
 *
 * 模型给出的 quote 不一定来自原文：落库前按“原文包含”校验，
 * 命中则标记 verified；未命中时退回到条目正文再试，仍失败则标记未核验，
 * 由归一化层降置信，供前台与人工复核优先处理。
 * 匹配忽略空白、全半角与常见标点；长 quote 被模型拆分/省略时按分句覆盖率判定。
 */

const PUNCT = /[\s\u3000，。；：、,.;:!?！？（）()【】\[\]{}<>《》"'“”‘’—…・·~`|/\\]+/gu;
const SEGMENT_SEP = /[\s\u3000，。；：、,.;:!?！？（）()【】\[\]{}<>《》"'“”‘’—…・·~`|/\\]+/u;

const MIN_QUOTE = 4;
const MIN_SEGMENT = 6;
const SEGMENT_COVERAGE = 0.6;

export function matchText(value) {
  return String(value ?? '')
    .normalize('NFKC')
    .replace(PUNCT, '')
    .toLowerCase();
}

function verifyAgainst(normalizedSource, candidate) {
  const quote = String(candidate ?? '').trim();
  const normalized = matchText(quote);
  if (normalized.length < MIN_QUOTE) return { status: 'missing' };
  if (normalizedSource.includes(normalized)) return { status: 'verified', matchedBy: 'quote' };

  const segments = quote
    .split(SEGMENT_SEP)
    .map((s) => matchText(s))
    .filter((s) => s.length >= MIN_SEGMENT);
  if (segments.length < 2) return { status: 'unverified' };
  const found = segments.filter((s) => normalizedSource.includes(s)).length;
  if (found >= 2 && found / segments.length >= SEGMENT_COVERAGE) {
    return { status: 'verified', matchedBy: 'segments' };
  }
  return { status: 'unverified' };
}

/** 原文只做一次归一化，列表内多个条目共用。 */
export function createVerifier(sourceText) {
  const normalizedSource = matchText(sourceText);
  return {
    enabled: normalizedSource.length > 0,
    verify(candidate) {
      if (!normalizedSource) return { status: 'missing' };
      return verifyAgainst(normalizedSource, candidate);
    },
  };
}

/**
 * 给单条证据打 verified/match；quote 未命中时用条目正文回退定位。
 * 返回 cited 表示模型原本是否给了引用，recovered 表示由正文回退补上。
 */
export function annotateEvidence(verifier, evidence, fallbacks = []) {
  const base = evidence && typeof evidence === 'object' ? { ...evidence } : { section: '', page: '', quote: '' };
  const quote = String(base.quote ?? '').trim();
  const cited = Boolean(quote);
  const candidates = [];
  if (quote) candidates.push({ text: quote, from: 'quote' });
  for (const fallback of fallbacks) {
    const value = String(fallback ?? '').trim();
    if (value && value !== quote) candidates.push({ text: value, from: 'requirement' });
  }
  for (const candidate of candidates) {
    const result = verifier.verify(candidate.text);
    if (result.status !== 'verified') continue;
    const recovered = candidate.from !== 'quote';
    if (recovered) base.quote = candidate.text.slice(0, 600);
    return {
      evidence: { ...base, verified: true, match: recovered ? 'requirement' : 'quote' },
      verified: true,
      cited,
      recovered,
    };
  }
  return {
    evidence: { ...base, verified: false, match: 'none' },
    verified: false,
    cited,
    recovered: false,
  };
}

function preferEvidence(a, b) {
  const ea = a?.evidence ?? {};
  const eb = b?.evidence ?? {};
  if (ea.verified && !eb.verified) return ea;
  if (eb.verified && !ea.verified) return eb;
  return String(ea.quote ?? '').length >= String(eb.quote ?? '').length ? ea : eb;
}

function maxConfidence(a, b) {
  if (a == null) return b ?? null;
  if (b == null) return a;
  return Math.max(a, b);
}

/** 同列表内按归一化后的正文去重，保留先出现项并合并布尔/置信度/证据。 */
export function dedupeItems(items, keyOf, merge) {
  const kept = new Map();
  let removed = 0;
  for (const item of items) {
    const rawKey = matchText(keyOf(item)).slice(0, 120);
    if (!rawKey) {
      kept.set(Symbol('unique'), item);
      continue;
    }
    const previous = kept.get(rawKey);
    if (!previous) {
      kept.set(rawKey, item);
      continue;
    }
    kept.set(rawKey, merge(previous, item));
    removed += 1;
  }
  return { items: [...kept.values()], removed };
}

/** 列表去重 + 证据核验 + 未核验降置信，返回新列表与统计。 */
export function applyEvidencePass(items, { keyOf, merge, fallbackOf, verifier, withConfidence = true }) {
  const deduped = dedupeItems(items, keyOf, merge);
  if (!verifier?.enabled) {
    return { items: deduped.items, removed: deduped.removed, checked: false };
  }
  const stats = { total: 0, verified: 0, unverified: 0, recovered: 0 };
  const list = deduped.items.map((item) => {
    const annotated = annotateEvidence(verifier, item.evidence, fallbackOf ? fallbackOf(item) : []);
    const next = { ...item, evidence: annotated.evidence };
    if (withConfidence && !annotated.verified && next.confidence != null) {
      next.confidence = Math.max(0.1, Math.round(next.confidence * 50) / 100);
    }
    stats.total += 1;
    if (annotated.verified) stats.verified += 1;
    else stats.unverified += 1;
    if (annotated.recovered) stats.recovered += 1;
    return next;
  });
  return { items: list, removed: deduped.removed, checked: true, stats };
}

export const mergeQualification = (a, b) => ({
  ...a,
  mandatory: Boolean(a.mandatory) || Boolean(b.mandatory),
  disqualifying: Boolean(a.disqualifying) || Boolean(b.disqualifying),
  confidence: maxConfidence(a.confidence, b.confidence),
  evidence: preferEvidence(a, b),
});

export const mergeScoringItem = (a, b) => ({
  ...a,
  maxScore:
    a.maxScore == null ? b.maxScore : b.maxScore == null ? a.maxScore : Math.max(a.maxScore, b.maxScore),
  confidence: maxConfidence(a.confidence, b.confidence),
  evidence: preferEvidence(a, b),
});

export const mergeKeyTerm = (a, b) => ({
  ...a,
  value: String(b.value ?? '').length > String(a.value ?? '').length ? b.value : a.value,
  evidence: preferEvidence(a, b),
});

export const mergeRisk = (a, b) => ({
  ...a,
  consequence:
    String(b.consequence ?? '').length > String(a.consequence ?? '').length ? b.consequence : a.consequence,
  confidence: maxConfidence(a.confidence, b.confidence),
  evidence: preferEvidence(a, b),
});

export const mergeClarification = (a, b) => ({
  ...a,
  reason: String(b.reason ?? '').length > String(a.reason ?? '').length ? b.reason : a.reason,
  evidence: preferEvidence(a, b),
});
