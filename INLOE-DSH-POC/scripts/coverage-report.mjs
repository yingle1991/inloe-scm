#!/usr/bin/env node
/**
 * 清单覆盖率评测：按企业标注清单的逐条命中出指标，替代“条数对比”。
 *
 * 用法：
 *   node scripts/coverage-report.mjs --results=/tmp/inloe-dsh-results
 *   node scripts/coverage-report.mjs --results=a.json,b.json --snapshot=checklist.json \
 *     --out=docs/覆盖率评测.csv --threshold=0.9
 *
 * 输入：
 *   - 网关归一化结果（含 checklist 字段）：直接使用；
 *   - 工具原始结果（仅含 checklistFindings）：需同时提供 --snapshot 快照，
 *     由网关归一化器按快照全集计算未判定项，避免模型漏输出抬高覆盖率。
 *   --snapshot 格式：{"profileId","version","items":[{"itemId","group","clause","content","consequence"}]}
 *
 * 输出：
 *   - CSV 逐份指标 + 控制台汇总（总体覆盖率、达标份数、未命中 Top N）。
 */
import fs from 'node:fs';
import path from 'node:path';
import { normalizeTenderAnalysis } from '../gateway/src/results/tenderAnalysis.mjs';

const ROOT = path.resolve(import.meta.dirname, '..');
const arg = (name, fallback) => {
  const hit = process.argv.find((a) => a.startsWith(`--${name}=`));
  return hit ? hit.split('=').slice(1).join('=') : fallback;
};

const RESULTS = path.resolve(arg('results', path.join('/tmp', 'inloe-dsh-results')));
const SNAPSHOT = arg('snapshot', '');
const OUT = path.resolve(arg('out', path.join(ROOT, 'docs', '覆盖率评测.csv')));
const THRESHOLD = Number(arg('threshold', '0.9'));

function readJson(file) {
  return JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\ufeff/, ''));
}

function listResults(input) {
  const parts = String(input)
    .split(',')
    .map((p) => p.trim())
    .filter(Boolean);
  const files = [];
  for (const part of parts) {
    const stat = fs.statSync(part);
    if (stat.isDirectory()) {
      for (const name of fs.readdirSync(part)) {
        if (!name.endsWith('.json')) continue;
        if (name.endsWith('.thinking.json')) continue;
        files.push(path.join(part, name));
      }
    } else {
      files.push(part);
    }
  }
  return files.sort();
}

/** 原始结果（checklistFindings）按快照归一化；已含 checklist 的直接取用 */
export function toChecklist(raw, snapshot) {
  if (raw?.checklist && Array.isArray(raw.checklist.findings)) return raw.checklist;
  if (!snapshot) return null;
  const normalized = normalizeTenderAnalysis(raw, { task: { input: { checklist: snapshot } } });
  return normalized.checklist ?? null;
}

export function summarize(rows, { threshold = THRESHOLD } = {}) {
  const total = rows.reduce((n, r) => n + r.total, 0);
  const covered = rows.reduce((n, r) => n + r.covered, 0);
  const missed = rows.reduce((n, r) => n + r.missed, 0);
  const notApplicable = rows.reduce((n, r) => n + r.notApplicable, 0);
  const unjudged = rows.reduce((n, r) => n + r.unjudged, 0);
  const judged = covered + missed + notApplicable;
  const passFiles = rows.filter((r) => r.coverageRate >= threshold).length;
  const judgedFiles = rows.filter((r) => r.total > 0 && r.unjudged === 0).length;
  const missedCounter = new Map();
  for (const row of rows) {
    for (const finding of row.findings ?? []) {
      if (finding.verdict !== 'miss') continue;
      const key = `${finding.itemId}\u0000${finding.clause}\u0000${finding.content}`;
      const entry = missedCounter.get(key) ?? {
        itemId: finding.itemId,
        clause: finding.clause,
        content: finding.content,
        count: 0,
      };
      entry.count += 1;
      missedCounter.set(key, entry);
    }
  }
  const topMissed = [...missedCounter.values()].sort((a, b) => b.count - a.count).slice(0, 10);
  return {
    files: rows.length,
    total,
    covered,
    missed,
    notApplicable,
    unjudged,
    judged,
    judgedRate: total === 0 ? 0 : Math.round((judged / total) * 1000) / 1000,
    coverageRate: total === 0 ? 0 : Math.round((covered / total) * 1000) / 1000,
    passFiles,
    judgedFiles,
    threshold,
    topMissed,
  };
}

function csvCell(value) {
  const s = String(value ?? '');
  return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
}

export function toCsv(rows) {
  const header = [
    'file',
    'taskId',
    'profileId',
    'version',
    'total',
    'covered',
    'missed',
    'notApplicable',
    'unjudged',
    'judgedRate',
    'coverageRate',
    'needsManualReview',
  ];
  const lines = [header.join(',')];
  for (const row of rows) {
    const judged = row.covered + row.missed + row.notApplicable;
    const judgedRate = row.total === 0 ? 0 : Math.round((judged / row.total) * 1000) / 1000;
    lines.push(
      [
        row.file,
        row.taskId,
        row.profileId,
        row.version,
        row.total,
        row.covered,
        row.missed,
        row.notApplicable,
        row.unjudged,
        judgedRate,
        row.coverageRate,
        row.needsManualReview,
      ]
        .map(csvCell)
        .join(','),
    );
  }
  return `${lines.join('\n')}\n`;
}

function main() {
  const snapshot = SNAPSHOT ? readJson(SNAPSHOT) : null;
  const files = listResults(RESULTS);
  const rows = [];
  const skipped = [];
  for (const file of files) {
    let raw;
    try {
      raw = readJson(file);
    } catch {
      skipped.push({ file, reason: 'JSON 解析失败' });
      continue;
    }
    const checklist = toChecklist(raw, snapshot);
    if (!checklist) {
      skipped.push({ file, reason: raw?.checklistFindings ? '缺少 --snapshot，无法确定全集' : '无清单结果' });
      continue;
    }
    rows.push({
      file: path.basename(file),
      taskId: checklist.taskId ?? raw.taskId ?? path.basename(file, '.json'),
      profileId: checklist.profileId ?? '',
      version: checklist.version ?? '',
      total: checklist.total,
      covered: checklist.covered,
      missed: checklist.missed,
      notApplicable: checklist.notApplicable,
      unjudged: checklist.unjudged,
      coverageRate: checklist.coverageRate,
      needsManualReview: checklist.needsManualReview,
      findings: checklist.findings,
    });
  }
  if (!rows.length) {
    console.error(`未找到可评测的清单结果（扫描 ${files.length} 个文件）。`);
    for (const item of skipped) console.error(`- ${item.file}：${item.reason}`);
    process.exitCode = 1;
    return;
  }
  fs.mkdirSync(path.dirname(OUT), { recursive: true });
  fs.writeFileSync(OUT, toCsv(rows));

  const summary = summarize(rows);
  console.log(`覆盖率评测：${summary.files} 份，清单条目 ${summary.total} 条`);
  console.log(
    `命中 ${summary.covered} / 未命中 ${summary.missed} / 不适用 ${summary.notApplicable} / 未判定 ${summary.unjudged}`,
  );
  console.log(
    `判定率 ${(summary.judgedRate * 100).toFixed(1)}%（无未判定条目 ${summary.judgedFiles}/${summary.files} 份）；命中率 ${(summary.coverageRate * 100).toFixed(1)}%`,
  );
  console.log(`命中率达标（≥${(summary.threshold * 100).toFixed(0)}%）${summary.passFiles}/${summary.files} 份`);
  if (summary.topMissed.length) {
    console.log('未命中 Top：');
    for (const item of summary.topMissed) {
      console.log(`  ${item.count} 次  ${item.clause || item.itemId}  ${String(item.content).slice(0, 40)}`);
    }
  }
  if (skipped.length) {
    console.log(`跳过 ${skipped.length} 个文件：`);
    for (const item of skipped) console.log(`  - ${item.file}：${item.reason}`);
  }
  console.log(`逐份指标：${OUT}`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === path.resolve(import.meta.filename)) {
  main();
}
