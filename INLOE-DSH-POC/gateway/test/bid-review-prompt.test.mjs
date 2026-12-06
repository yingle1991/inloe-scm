import test from 'node:test';
import assert from 'node:assert/strict';
import { PROMPT_VERSION, buildBidReviewPrompt } from '../src/prompts/bid-review.mjs';

const task = { taskId: 'task_1', taskType: 'tender-analysis', projectId: 'project_001' };
const checklist = {
  profileId: 'ann_default',
  version: 2,
  items: [
    { itemId: 'ani_1', group: '禁止情形', clause: '1.4.3（1）', content: '利害关系', consequence: '禁止投标' },
    { itemId: 'ani_2', group: '符合性审查', clause: '（1）', content: '缺少公章', consequence: '否决投标' },
  ],
};

test('prompt version is v5', () => {
  assert.equal(PROMPT_VERSION, 'bid-review/v5');
});

test('injects checklist items and judgment rules when snapshot provided', () => {
  const prompt = buildBidReviewPrompt({
    task,
    fileId: 'file_1',
    docText: '招标原文',
    requirements: '解析',
    checklist,
  });
  assert.match(prompt, /企业标注清单（ann_default v2，共 2 条）/);
  assert.match(prompt, /\[ani_1\] 禁止情形 \/ 1\.4\.3（1）：利害关系（后果：禁止投标）/);
  assert.match(prompt, /checklistFindings/);
  assert.match(prompt, /verdict=hit/);
  assert.match(prompt, /不得新增 itemId/);
});

test('falls back to free enumeration without checklist', () => {
  const prompt = buildBidReviewPrompt({
    task,
    fileId: 'file_1',
    docText: '招标原文',
    requirements: '解析',
  });
  assert.doesNotMatch(prompt, /企业标注清单（/);
  assert.match(prompt, /按原文条款位置逐条枚举/);
});

test('113 条集团清单按默认预算可完整注入，不漏条目', () => {
  const items = Array.from({ length: 113 }, (_, i) => ({
    itemId: `ani_${i + 1}`,
    group: `合规-第${(i % 16) + 1}组`,
    clause: `1.${i + 1}`,
    content: '判定：投标保证金金额超过项目估算价2%或80万元上限；依据：《招标投标法实施条例》第26条；整改：按法定上限设置',
    consequence: '致命',
  }));
  const prompt = buildBidReviewPrompt({
    task,
    fileId: 'file_1',
    docText: '招标原文',
    requirements: '解析',
    checklist: { profileId: 'ann_group', version: 1, items },
  });
  assert.match(prompt, /共 113 条/);
  assert.match(prompt, /\[ani_113\]/, '最后一条必须注入');
  assert.doesNotMatch(prompt, /因长度限制未展示/);
});
