#!/usr/bin/env node
/**
 * 准确率基线对比：人工计数 vs AI 计数
 *
 * 用法：
 *   node scripts/baseline-compare.mjs
 *   node scripts/baseline-compare.mjs --manifest=docs/准确率基线样本清单.csv \
 *     --ai=docs/准确率基线-AI结果汇总.csv --out=docs/准确率基线-对比表.csv
 *
 * 人工列在样本清单中填写：资格条件数、评分项数、关键条款数、风险条数。
 * 计数口径须与 tender-analysis/v1 数组一致（细粒度）：
 *   - 关键条款：一条独立约定
 *   - 风险：一个具体风险/废标情形
 *   - 评分项：最细可独立给分项（打分点）
 * 备注含“不纳入基线”或“重复文件”的行自动跳过。
 */
import fs from 'node:fs';
import path from 'node:path';

const ROOT = path.resolve(import.meta.dirname, '..');
const arg = (name, fallback) => {
  const hit = process.argv.find((a) => a.startsWith(`--${name}=`));
  return hit ? hit.split('=').slice(1).join('=') : fallback;
};

const MANIFEST = path.resolve(arg('human', arg('manifest', path.join(ROOT, 'docs', '准确率基线样本清单.csv'))));
const AI = path.resolve(arg('ai', path.join(ROOT, 'docs', '准确率基线-AI结果汇总.csv')));
const OUT = path.resolve(arg('out', path.join(ROOT, 'docs', '准确率基线-对比表.csv')));

function parseCsv(text) {
  const src = text.replace(/^\ufeff/, '');
  const rows = [];
  let row = [];
  let cell = '';
  let quoted = false;
  for (let i = 0; i < src.length; i++) {
    const ch = src[i];
    if (quoted) {
      if (ch === '"' && src[i + 1] === '"') { cell += '"'; i++; }
      else if (ch === '"') quoted = false;
      else cell += ch;
    } else if (ch === '"') quoted = true;
    else if (ch === ',') { row.push(cell); cell = ''; }
    else if (ch === '\n') { row.push(cell); rows.push(row); row = []; cell = ''; }
    else if (ch !== '\r') cell += ch;
  }
  if (cell !== '' || row.length) { row.push(cell); rows.push(row); }
  return rows.filter((r) => r.some((c) => c.trim() !== ''));
}

function toObjects(rows) {
  const header = rows[0].map((h) => h.trim());
  return rows.slice(1).map((r) => Object.fromEntries(header.map((h, i) => [h, (r[i] ?? '').trim()])));
}

const norm = (s) => String(s ?? '').normalize('NFC').trim();
const num = (s) => {
  const t = String(s ?? '').trim();
  if (t === '') return null;
  const n = Number(t);
  return Number.isFinite(n) ? n : null;
};
const fmt = (n) => (n == null ? '' : String(n));
const delta = (ai, human) => (ai == null || human == null ? '' : ai - human > 0 ? `+${ai - human}` : String(ai - human));

const manifest = toObjects(parseCsv(fs.readFileSync(MANIFEST, 'utf8')));
const aiRows = toObjects(parseCsv(fs.readFileSync(AI, 'utf8')));
const aiByName = new Map(aiRows.map((r) => [norm(r['文件名称']), r]));

const FIELDS = [
  { key: 'qualifications', human: '资格条件数', ai: '资格条件数', label: '资格条件' },
  { key: 'scoring', human: '评分项数', ai: '评分项数', label: '评分项' },
  { key: 'keyTerms', human: '关键条款数', ai: '关键条款数', label: '关键条款' },
  { key: 'risks', human: '风险条数', ai: '风险条数', label: '风险' },
];

const excludes = (note) => /不纳入基线|重复文件/.test(note ?? '');

const out = [];
const stats = Object.fromEntries(FIELDS.map((f) => [f.key, { n: 0, exact: 0, abs: 0, human: 0, ai: 0 }]));
let unlabeled = 0;
let missingAi = 0;

for (const m of manifest) {
  const note = m['备注'] ?? m['差异说明'] ?? '';
  if (excludes(note)) continue;
  const name = norm(m['文件名称']);
  const ai = aiByName.get(name);
  if (!ai) { missingAi++; }
  const row = {
    序号: m['序号'],
    文件名称: name,
    状态: ai?.['状态'] ?? '无AI结果',
    标注人: m['标注人'] ?? '',
  };
  for (const f of FIELDS) {
    const human = num(m[f.human]);
    const aiVal = ai ? num(ai[f.ai]) : null;
    row[`${f.label}_人工`] = fmt(human);
    row[`${f.label}_AI`] = fmt(aiVal);
    row[`${f.label}_差`] = delta(aiVal, human);
    if (human != null && aiVal != null) {
      const s = stats[f.key];
      s.n += 1;
      if (human === aiVal) s.exact += 1;
      s.abs += Math.abs(aiVal - human);
      s.human += human;
      s.ai += aiVal;
    }
  }
  if (FIELDS.every((f) => num(m[f.human]) == null)) unlabeled += 1;
  row['备注'] = note;
  out.push(row);
}

const headers = [
  '序号', '文件名称', '状态', '标注人',
  '资格条件_人工', '资格条件_AI', '资格条件_差',
  '评分项_人工', '评分项_AI', '评分项_差',
  '关键条款_人工', '关键条款_AI', '关键条款_差',
  '风险_人工', '风险_AI', '风险_差',
  '备注',
];
const esc = (v) => (/[",\n]/.test(String(v ?? '')) ? `"${String(v ?? '').replace(/"/g, '""')}"` : String(v ?? ''));
const lines = [headers.join(',')];
for (const r of out) lines.push(headers.map((h) => esc(r[h])).join(','));
fs.writeFileSync(OUT, '\ufeff' + lines.join('\n') + '\n');

console.log(`对比表已写入 ${OUT}（${out.length} 份有效样本）`);
if (unlabeled) console.log(`提示：${unlabeled} 份尚未填写人工计数，相关指标不参与计算`);
if (missingAi) console.log(`警告：${missingAi} 份在 AI 汇总中未找到同名结果`);

const pad = (s, n) => String(s).padEnd(n);
console.log('');
console.log(pad('字段', 10) + pad('已标', 6) + pad('完全一致', 10) + pad('一致率', 10) + pad('平均绝对偏差', 16) + pad('人工合计', 10) + pad('AI合计', 8) + 'AI/人工');
for (const f of FIELDS) {
  const s = stats[f.key];
  const rate = s.n ? `${((s.exact / s.n) * 100).toFixed(1)}%` : '—';
  const mae = s.n ? (s.abs / s.n).toFixed(2) : '—';
  const ratio = s.human > 0 ? (s.ai / s.human).toFixed(2) : '—';
  console.log(pad(f.label, 10) + pad(s.n, 6) + pad(s.exact, 10) + pad(rate, 10) + pad(mae, 16) + pad(s.human, 10) + pad(s.ai, 8) + ratio);
}
