/**
 * 结果 JSON 抢救：只修复定界符（缺 } / 缺逗号 / 结尾截断），并校验业务结构。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { salvageSubmittedResult } from '../src/results/salvage.mjs';

const wrap = (args) => `Tool call "inloe_result_submit": Expected double-quoted property name in JSON at position 9\nReceived arguments:\n${args}`;

test('报错文本里换行被再转义成字面 \\n 时也能抢救', () => {
  const broken = VALID.replace(
    '"quote":"工期 90 天"}},{"term"',
    '"quote":"工期 90 天"},{"term"',
  );
  const escaped = wrap(broken).replace(/\n/g, '\\n');
  const salvaged = salvageSubmittedResult(escaped);
  assert.ok(salvaged, '字面 \\n 应被还原后继续修复');
  assert.equal(salvaged.result.keyTerms[1].term, '保证金');
});

const VALID = JSON.stringify({
  taskId: 'task_1',
  result: {
    status: 'succeeded',
    summary: '解析完成',
    keyTerms: [
      { term: '工期', value: '90天', evidence: { section: '1.1', page: '', quote: '工期 90 天' } },
      { term: '保证金', value: '3000元', evidence: { section: '1.2', page: '', quote: '保证金 3000' } },
    ],
    risks: [],
  },
});

test('合法参数直接采用，不做修复', () => {
  const salvaged = salvageSubmittedResult(wrap(VALID));
  assert.ok(salvaged);
  assert.equal(salvaged.repairs, 0);
  assert.equal(salvaged.result.keyTerms.length, 2);
});

test('第二个元素缺对象闭合 }：在逗号前补 } 后可用', () => {
  const broken = VALID.replace(
    '"quote":"工期 90 天"}},{"term"',
    '"quote":"工期 90 天"},{"term"',
  );
  assert.throws(() => JSON.parse(broken), /JSON/);
  const salvaged = salvageSubmittedResult(wrap(broken));
  assert.ok(salvaged, '应能抢救');
  assert.ok(salvaged.repairs >= 1);
  assert.equal(salvaged.result.keyTerms.length, 2);
  assert.equal(salvaged.result.keyTerms[1].term, '保证金');
});

test('连续多个元素缺闭合 } 时逐个补齐', () => {
  const args = JSON.stringify({
    taskId: 'task_2',
    result: {
      status: 'succeeded',
      keyTerms: [
        { term: 'a', value: '1', evidence: { section: 's1', page: '', quote: 'q1' } },
        { term: 'b', value: '2', evidence: { section: 's2', page: '', quote: 'q2' } },
        { term: 'c', value: '3', evidence: { section: 's3', page: '', quote: 'q3' } },
      ],
    },
  });
  const broken = args
    .replace('"quote":"q1"}},', '"quote":"q1"},')
    .replace('"quote":"q2"}},', '"quote":"q2"},');
  const salvaged = salvageSubmittedResult(wrap(broken));
  assert.ok(salvaged);
  assert.ok(salvaged.repairs >= 2);
  assert.equal(salvaged.result.keyTerms.length, 3);
});

test('流在结尾被截断：按栈顺序补齐 ] }', () => {
  const cut = VALID.slice(0, -2);
  const salvaged = salvageSubmittedResult(wrap(cut));
  assert.ok(salvaged);
  assert.ok(salvaged.repairs >= 1);
  assert.equal(salvaged.result.keyTerms.length, 2);
});

test('结构不符合业务结果时拒绝采用', () => {
  const args = JSON.stringify({ taskId: 'task_3', result: { status: 'succeeded', summary: '只有摘要' } });
  assert.equal(salvageSubmittedResult(wrap(args)), null);
});

test('容器闭合缺失导致后续字段被吞：回到一级字段并保留全部结果', () => {
  const args = JSON.stringify({
    taskId: 'task_4',
    result: {
      status: 'succeeded',
      summary: '摘要',
      scoring: { method: '综合评分', items: [{ item: '价格', maxScore: 30 }] },
      keyTerms: [{ term: '工期', value: '90天', evidence: { section: '1.1', quote: '工期90天' } }],
      risks: [{ type: '废标', description: '未盖章', consequence: '否决投标' }],
      clarifications: [{ question: '付款节点？', reason: '原文未明确' }],
    },
  });
  // scoring 的对象闭合 } 漏写，keyTerms 起被吞进 scoring
  const broken = args.replace('"items":[{"item":"价格","maxScore":30}]},"keyTerms"', '"items":[{"item":"价格","maxScore":30}],"keyTerms"');
  assert.throws(() => JSON.parse(broken), /JSON/);
  const salvaged = salvageSubmittedResult(wrap(broken));
  assert.ok(salvaged, '应能抢救');
  assert.equal(salvaged.result.scoring.items.length, 1);
  assert.equal(salvaged.result.keyTerms.length, 1);
  assert.equal(salvaged.result.risks.length, 1);
  assert.equal(salvaged.result.clarifications.length, 1);
});

test('清单判定段内个别条目损坏：按条目修复，仅丢弃坏条目', () => {
  const broken = [
    '{"taskId":"task_5","result":{"status":"succeeded","summary":"摘要"',
    ',"checklistFindings":[',
    '{"itemId":"ani_1","verdict":"hit","note":"命中"}',
    ',{"itemId":"ani_2","verdict":"miss","note":"证据", "evidence":{"section":"1.1","quote":"原文"}',
    ',{"note":"","itemId":"","verdict":"miss"}}',
    ',{"itemId":"ani_3","verdict":"miss","note":"未命中"}',
    '],"keyTerms":[{"term":"工期","value":"90天"}]}}',
  ].join('');
  assert.throws(() => JSON.parse(broken), /JSON/);
  const salvaged = salvageSubmittedResult(wrap(broken));
  assert.ok(salvaged, '应能抢救');
  const ids = salvaged.result.checklistFindings.map((it) => it.itemId);
  assert.ok(ids.includes('ani_1'));
  assert.ok(ids.includes('ani_3'));
  assert.ok(salvaged.result.keyTerms.length === 1);
});

test('有清单条目却修成空判定时拒绝；无清单任务的空数组可接受', () => {
  const withItems = '{"taskId":"t","result":{"status":"succeeded","summary":"s","risks":[],"checklistFindings":[],"itemId":"ani_1"}}';
  assert.equal(salvageSubmittedResult(wrap(withItems)), null);
  const emptyFindings = VALID.replace('"risks":[]', '"risks":[],"checklistFindings":[]');
  const salvaged = salvageSubmittedResult(wrap(emptyFindings));
  assert.ok(salvaged);
  assert.equal(salvaged.result.checklistFindings.length, 0);
});

test('没有参数原文或错误不可修复时返回 null', () => {
  assert.equal(salvageSubmittedResult('MALFORMED_RESPONSE: Unterminated string in JSON'), null);
  assert.equal(salvageSubmittedResult(wrap('{"taskId": }')), null);
});
