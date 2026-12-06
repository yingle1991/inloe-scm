/**
 * 覆盖率评测脚本：归一化结果直取、原始结果按快照归一化、汇总与 CSV 口径。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { toChecklist, summarize, toCsv } from '../../scripts/coverage-report.mjs';

const SNAPSHOT = {
  profileId: 'profile_group_001',
  version: 1,
  items: [
    { itemId: 'C01', group: '合规', clause: '1.4.1', content: '投标人资格', consequence: '废标' },
    { itemId: 'C02', group: '合规', clause: '1.4.3', content: '禁止投标情形', consequence: '废标' },
    { itemId: 'C03', group: '完整性', clause: '2.1', content: '投标文件组成', consequence: '澄清' },
  ],
};

test('原始结果按快照归一化：漏输出与未知 ID 计入未判定，不抬高覆盖率', () => {
  const raw = {
    taskId: 'task_raw',
    checklistFindings: [
      { itemId: 'C01', verdict: 'hit', note: '符合' },
      { itemId: 'C02', verdict: 'miss' },
      { itemId: 'X99', verdict: 'hit' },
    ],
  };
  const checklist = toChecklist(raw, SNAPSHOT);
  assert.equal(checklist.total, 3);
  assert.equal(checklist.covered, 1);
  assert.equal(checklist.missed, 1);
  assert.equal(checklist.unjudged, 1, 'C03 未输出应计入未判定');
  assert.equal(checklist.coverageRate, 0.333);
  assert.equal(checklist.needsManualReview, true);
});

test('已归一化结果（含 checklist）直接取用，不依赖快照', () => {
  const normalized = {
    checklist: {
      total: 2,
      covered: 2,
      missed: 0,
      notApplicable: 0,
      unjudged: 0,
      coverageRate: 1,
      needsManualReview: false,
      findings: [{ itemId: 'C01', verdict: 'hit' }, { itemId: 'C02', verdict: 'hit' }],
    },
  };
  const checklist = toChecklist(normalized, null);
  assert.equal(checklist.coverageRate, 1);
});

test('汇总：总体覆盖率、达标份数与未命中 Top', () => {
  const rows = [
    {
      file: 'a.json',
      taskId: 'task_a',
      total: 3,
      covered: 3,
      missed: 0,
      notApplicable: 0,
      unjudged: 0,
      coverageRate: 1,
      needsManualReview: false,
      findings: [],
    },
    {
      file: 'b.json',
      taskId: 'task_b',
      total: 3,
      covered: 1,
      missed: 2,
      notApplicable: 0,
      unjudged: 0,
      coverageRate: 0.333,
      needsManualReview: true,
      findings: [
        { itemId: 'C02', clause: '1.4.3', content: '禁止投标情形', verdict: 'miss' },
        { itemId: 'C03', clause: '2.1', content: '投标文件组成', verdict: 'miss' },
      ],
    },
  ];
  const summary = summarize(rows, { threshold: 0.9 });
  assert.equal(summary.files, 2);
  assert.equal(summary.total, 6);
  assert.equal(summary.covered, 4);
  assert.equal(summary.coverageRate, 0.667);
  assert.equal(summary.passFiles, 1);
  assert.equal(summary.judgedRate, 1);
  assert.equal(summary.judgedFiles, 2);
  assert.equal(summary.topMissed.length, 2);
  assert.equal(summary.topMissed[0].itemId, 'C02');
});

test('CSV 输出含表头并按需转义', () => {
  const csv = toCsv([
    {
      file: 'a,b.json',
      taskId: 'task_1',
      profileId: 'p1',
      version: 1,
      total: 1,
      covered: 1,
      missed: 0,
      notApplicable: 0,
      unjudged: 0,
      coverageRate: 1,
      needsManualReview: false,
    },
  ]);
  const [header, row] = csv.trimEnd().split('\n');
  assert.match(header, /^file,taskId,/);
  assert.match(row, /^"a,b\.json",task_1,/);
});
