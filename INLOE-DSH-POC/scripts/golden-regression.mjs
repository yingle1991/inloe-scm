#!/usr/bin/env node
/**
 * 金标回归：用固定样本检查“条数不回退 + 证据可核验”。
 *
 * 清单来自 docs/金标回归清单.csv（22 份人工标注样本，基准条数取 v2 AI 结果）；
 * 源文件与结果 JSON 路径由运行环境填写（真实标书只放 /tmp 等外部目录，不入库）。
 *
 * 用法：
 *   node scripts/golden-regression.mjs --init            # 生成清单（已有则拒绝，除非 --force）
 *   node scripts/golden-regression.mjs --check           # 只校验清单路径是否齐备
 *   node scripts/golden-regression.mjs --tolerance=0     # 跑回归，条数偏差超限即失败
 *   node scripts/golden-regression.mjs --out=/tmp/golden-result.csv
 *
 * 每行路径填法：
 *   源文件路径   —— Tika 抽取后的纯文本（UTF-8），或原始 txt；仅用于证据核验
 *   结果JSON路径 —— 网关原始结果（含 qualifications/scoring/... 或 checklistFindings）
 */
import fs from 'node:fs';
import path from 'node:path';
import { normalizeTenderAnalysis } from '../gateway/src/results/tenderAnalysis.mjs';

const ROOT = path.resolve(import.meta.dirname, '..');
const arg = (name, fallback) => {
  const hit = process.argv.find((a) => a.startsWith(`--${name}=`));
  return hit ? hit.split('=').slice(1).join('=') : fallback;
};
const flag = (name) => process.argv.includes(`--${name}`);

const MANIFEST = path.resolve(arg('manifest', path.join(ROOT, 'docs', '金标回归清单.csv')));
const OUT = path.resolve(arg('out', path.join(ROOT, 'docs', '金标回归结果.csv')));
const TOLERANCE = Number(arg('tolerance', '0'));
const ANNOTATION = path.join(ROOT, 'docs', '准确率基线标注-招标样本24份.csv');
const AI_SUMMARY = path.join(ROOT, 'docs', '准确率基线-AI结果汇总.csv');

const COLUMNS = [
  '文件名称',
  '源文件路径',
  '结果JSON路径',
  '人工资格条件数',
  '人工评分项数',
  '人工关键条款数',
  '人工风险条数',
  '基准资格条件数',
  '基准评分项数',
  '基准关键条款数',
  '基准风险条数',
  '最低证据核验率',
];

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
  return rows.filter((r) => r.some((v) => v.trim() !== ''));
}

function toObjects(rows) {
  const header = rows[0].map((h) => h.trim());
  return rows.slice(1).map((r) => Object.fromEntries(header.map((h, i) => [h, (r[i] ?? '').trim()])));
}

function writeCsv(file, header, rows) {
  const esc = (v) => {
    const s = String(v ?? '');
    return /[",\n]/.test(s) ? `"${s.replaceAll('"', '""')}"` : s;
  };
  const body = [header, ...rows].map((r) => r.map(esc).join(',')).join('\n');
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, `\ufeff${body}\n`, 'utf8');
}

const norm = (s) => String(s ?? '').normalize('NFC').trim();

function initManifest() {
  if (fs.existsSync(MANIFEST) && !flag('force')) {
    console.error(`清单已存在：${MANIFEST}；如需重建请加 --force`);
    process.exit(2);
  }
  const annotations = toObjects(parseCsv(fs.readFileSync(ANNOTATION, 'utf8')));
  const aiRows = toObjects(parseCsv(fs.readFileSync(AI_SUMMARY, 'utf8')));
  const aiByName = new Map(aiRows.map((r) => [norm(r['文件名称']), r]));
  const rows = annotations.map((row) => {
    const ai = aiByName.get(norm(row['文件名称']));
    return [
      row['文件名称'],
      '',
      '',
      row['资格条件数'],
      row['评分项数'],
      row['关键条款数'],
      row['风险条数'],
      ai?.['资格条件数'] ?? '',
      ai?.['评分项数'] ?? '',
      ai?.['关键条款数'] ?? '',
      ai?.['风险条数'] ?? '',
      '',
    ];
  });
  writeCsv(MANIFEST, COLUMNS, rows);
  console.log(`已生成 ${path.relative(ROOT, MANIFEST)}：${rows.length} 份样本，路径待填写`);
}

function loadManifest() {
  if (!fs.existsSync(MANIFEST)) {
    console.error(`缺少清单：${path.relative(ROOT, MANIFEST)}，先运行 --init`);
    process.exit(2);
  }
  return toObjects(parseCsv(fs.readFileSync(MANIFEST, 'utf8')));
}

function resolvePath(value) {
  if (!value) return '';
  const candidate = path.isAbsolute(value) ? value : path.resolve(ROOT, value);
  return fs.existsSync(candidate) ? candidate : '';
}

function check(rows) {
  let missing = 0;
  for (const row of rows) {
    const name = row['文件名称'];
    const source = resolvePath(row['源文件路径']);
    const result = resolvePath(row['结果JSON路径']);
    if (!source || !result) {
      missing += 1;
      console.error(`未齐备：${name}${source ? '' : ' [源文件]'}${result ? '' : ' [结果JSON]'}`);
    }
  }
  console.log(`清单 ${rows.length} 份，未齐备 ${missing} 份`);
  process.exit(missing ? 2 : 0);
}

function readRawResult(file) {
  const json = JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\ufeff/, ''));
  return json && typeof json === 'object' && json.result && typeof json.result === 'object'
    ? json.result
    : json;
}

const COUNT_FIELDS = [
  { key: 'qualifications', base: '基准资格条件数', get: (r) => r.qualifications?.length ?? 0 },
  { key: 'scoring', base: '基准评分项数', get: (r) => r.scoring?.items?.length ?? 0 },
  { key: 'keyTerms', base: '基准关键条款数', get: (r) => r.keyTerms?.length ?? 0 },
  { key: 'risks', base: '基准风险条数', get: (r) => r.risks?.length ?? 0 },
];

function run(rows) {
  const outRows = [];
  const stats = { run: 0, skipped: 0, failed: 0, rates: [] };
  for (const row of rows) {
    const name = row['文件名称'];
    const sourcePath = resolvePath(row['源文件路径']);
    const resultPath = resolvePath(row['结果JSON路径']);
    if (!sourcePath || !resultPath) {
      stats.skipped += 1;
      outRows.push([name, ...Array(10).fill(''), 'SKIP', '路径未齐备']);
      continue;
    }
    const sourceText = fs.readFileSync(sourcePath, 'utf8');
    const raw = readRawResult(resultPath);
    const result = normalizeTenderAnalysis(raw, { sourceText });
    const counts = Object.fromEntries(COUNT_FIELDS.map((f) => [f.key, f.get(result)]));
    const deltas = {};
    let countOk = true;
    for (const field of COUNT_FIELDS) {
      const expected = Number(row[field.base] ?? Number.NaN);
      const delta = Number.isFinite(expected) ? counts[field.key] - expected : null;
      deltas[field.key] = delta;
      if (delta != null && Math.abs(delta) > TOLERANCE) countOk = false;
    }
    const evidence = result.quality?.evidence;
    const rate = evidence && evidence.verified + evidence.unverified > 0
      ? Math.round((evidence.verified / (evidence.verified + evidence.unverified)) * 1000) / 1000
      : null;
    if (rate != null) stats.rates.push(rate);
    const minRateRaw = row['最低证据核验率'];
    const minRate = minRateRaw === '' ? null : Number(minRateRaw);
    const rateOk = minRate == null || rate == null ? true : rate >= minRate;
    const pass = countOk && rateOk;
    if (!pass) stats.failed += 1;
    stats.run += 1;
    const duplicates = result.quality?.duplicatesRemoved ?? {};
    const removed = Object.values(duplicates).reduce((sum, n) => sum + (Number(n) || 0), 0);
    outRows.push([
      name,
      counts.qualifications,
      deltas.qualifications ?? '',
      counts.scoring,
      deltas.scoring ?? '',
      counts.keyTerms,
      deltas.keyTerms ?? '',
      counts.risks,
      deltas.risks ?? '',
      rate ?? '',
      removed,
      pass ? 'PASS' : 'FAIL',
      rate == null ? '原文缺失，未核验' : '',
    ]);
  }

  const header = [
    '文件名称',
    '资格条件数', '资格差',
    '评分项数', '评分差',
    '关键条款数', '关键条款差',
    '风险数', '风险差',
    '证据核验率',
    '去重移除',
    '结论',
    '备注',
  ];
  writeCsv(OUT, header, outRows);
  const avg = stats.rates.length
    ? Math.round((stats.rates.reduce((a, b) => a + b, 0) / stats.rates.length) * 1000) / 1000
    : null;
  console.log(`已写入 ${path.relative(ROOT, OUT)}`);
  console.log(`样本 ${rows.length}：执行 ${stats.run}，跳过 ${stats.skipped}，失败 ${stats.failed}`);
  console.log(`证据核验率：平均 ${avg ?? '—'}，最低 ${stats.rates.length ? Math.min(...stats.rates) : '—'}`);
  if (stats.failed > 0 || stats.run === 0) process.exit(1);
}

const rows = flag('init') ? null : loadManifest();
if (flag('init')) initManifest();
else if (flag('check')) check(rows);
else run(rows);
