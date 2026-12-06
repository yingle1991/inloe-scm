#!/usr/bin/env node
/**
 * T3 长稳与成本基线渲染
 *
 * 读取 load-test.mjs 产出的结果 JSON（可为多个），容错渲染中文 Markdown 表：
 * 文件 | 并发 | 时长 | 任务数 | 成功率 | P50(ms) | P95(ms) | Max(ms) | 峰值RSS(MB) | 说明
 * 缺字段一律显示 `-`，不因单个文件读取失败而中断。
 *
 * 用法：
 *   node scripts/cost-baseline.mjs                     # 默认 ../docs/W2-压测结果-8c.json ../docs/W2-压测结果-16c.json
 *   node scripts/cost-baseline.mjs ../docs/W2-压测结果-soak.json
 */
import path from 'node:path';
import { readFile } from 'node:fs/promises';

const DEFAULT_FILES = ['../docs/W2-压测结果-8c.json', '../docs/W2-压测结果-16c.json'];
const DASH = '-';

const num = (value) => (typeof value === 'number' && Number.isFinite(value) ? value : null);

function cell(value) {
  return value == null || value === '' ? DASH : String(value);
}

function fmtDuration(ms) {
  if (!Number.isFinite(ms) || ms < 0) return DASH;
  if (ms >= 3600000) return `${Number((ms / 3600000).toFixed(2))}h`;
  if (ms >= 60000) return `${Number((ms / 60000).toFixed(2))}m`;
  if (ms >= 1000) return Number.isInteger(ms / 1000) ? `${ms / 1000}s` : `${Number((ms / 1000).toFixed(1))}s`;
  return `${ms}ms`;
}

function fmtTaskCount(tasks) {
  if (!tasks || typeof tasks !== 'object') return DASH;
  const created = num(tasks.created);
  if (created == null) return DASH;
  const parts = [];
  for (const [key, label] of [
    ['completed', '完成'],
    ['canceled', '取消'],
    ['failed', '失败'],
  ]) {
    const v = num(tasks[key]);
    if (v != null) parts.push(`${label} ${v}`);
  }
  return parts.length ? `${created}（${parts.join('，')}）` : String(created);
}

function fmtRate(value) {
  const v = num(value);
  if (v == null) return DASH;
  return `${(v * 100).toFixed(1)}%`;
}

function fmtNote(data) {
  if (!data) return DASH;
  const parts = [];
  if (data.runtime) parts.push(String(data.runtime));
  if (typeof data.pass === 'boolean') parts.push(data.pass ? 'pass=true' : 'pass=false');
  if (num(data.cancelRatio) != null) parts.push(`取消率 ${(data.cancelRatio * 100).toFixed(0)}%`);
  const zombies = num(data.processes?.zombies);
  if (zombies != null) parts.push(`僵尸进程 ${zombies}`);
  const childMb = num(data.rss?.dshChildrenSumMb);
  if (childMb != null) parts.push(`子进程峰值 ${childMb}MB`);
  const errors = Array.isArray(data.errors) ? data.errors.length : null;
  if (errors) parts.push(`错误样本 ${errors}`);
  if (data.at) parts.push(`采集 ${data.at}`);
  return parts.length ? parts.join('；') : DASH;
}

function rowOf(fileLabel, data, error) {
  if (!data) {
    return [fileLabel, DASH, DASH, DASH, DASH, DASH, DASH, DASH, DASH, `读取失败：${error ?? '未知错误'}`];
  }
  const latency = data.latencyMs ?? {};
  const rss = num(data.rss?.gatewayMb);
  return [
    fileLabel,
    cell(data.concurrency),
    fmtDuration(num(data.durationMs)),
    fmtTaskCount(data.tasks),
    fmtRate(data.successRate),
    cell(num(latency.p50)),
    cell(num(latency.p95)),
    cell(num(latency.max)),
    rss == null ? DASH : rss.toFixed(1),
    fmtNote(data),
  ];
}

async function loadOne(filePath) {
  try {
    const text = await readFile(filePath, 'utf8');
    const data = JSON.parse(text);
    if (!data || typeof data !== 'object' || Array.isArray(data)) {
      return { data: null, error: '内容不是 JSON 对象' };
    }
    return { data, error: null };
  } catch (err) {
    return { data: null, error: err.code === 'ENOENT' ? '文件不存在' : err.message };
  }
}

async function main() {
  const args = process.argv.slice(2).filter((a) => !a.startsWith('--'));
  const targets = args.length > 0 ? args : DEFAULT_FILES;
  const headers = ['文件', '并发', '时长', '任务数', '成功率', 'P50(ms)', 'P95(ms)', 'Max(ms)', '峰值RSS(MB)', '说明'];
  const rows = [];

  for (const target of targets) {
    const abs = path.resolve(process.cwd(), target);
    const label = path.relative(process.cwd(), abs) || path.basename(abs);
    const { data, error } = await loadOne(abs);
    rows.push(rowOf(label, data, error));
  }

  const escape = (value) => String(value).replace(/\|/g, '\\|').replace(/\r?\n/g, ' ');
  const lines = [
    '## 长稳与成本基线',
    '',
    `| ${headers.join(' | ')} |`,
    `| ${headers.map(() => '---').join(' | ')} |`,
    ...rows.map((row) => `| ${row.map(escape).join(' | ')} |`),
    '',
    `> 数据来源：load-test.mjs 结果 JSON；峰值RSS为网关进程峰值，子进程合计见「说明」列。`,
  ];

  console.log(lines.join('\n'));
  process.exit(0);
}

main().catch((err) => {
  console.error('[cost] 渲染失败', err?.stack ?? err);
  process.exit(1);
});
