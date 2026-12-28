import test from 'node:test';
import assert from 'node:assert/strict';
import { PROMPT_VERSION, buildTenderCheckPrompt } from '../src/prompts/tender-check.mjs';
import { assertTaskProfile, resolveToolAllowlist } from '../src/auth.mjs';

const task = { taskId: 'task_check', taskType: 'BID_TENDER_CHECK', projectId: 'project_001' };
const checklist = {
  profileId: 'ann_group',
  version: 2,
  items: [
    { itemId: 'ani_1', group: '禁止情形', clause: '1.4.3（1）', content: '利害关系', consequence: '禁止投标' },
    { itemId: 'ani_2', group: '符合性审查', clause: '（1）', content: '缺少公章', consequence: '否决投标' },
  ],
};

test('tender check prompt version is v6', () => {
  assert.equal(PROMPT_VERSION, 'tender-check/v6');
});

test('tender check prompt filters irrelevant checklist items and keeps compact output', () => {
  const prompt = buildTenderCheckPrompt({
    task,
    fileId: 'file_1',
    docText: '招标原文',
    requirements: '按清单检查',
    checklist,
  });
  assert.match(prompt, /任务类型 BID_TENDER_CHECK/);
  assert.match(prompt, /\[ani_1\] 禁止情形 \/ 1\.4\.3（1）：利害关系（后果：禁止投标）/);
  assert.match(prompt, /\[ani_2\]/);
  assert.match(prompt, /tenderProfile/);
  assert.match(prompt, /skippedItemIds/);
  assert.match(prompt, /violations/);
  assert.match(prompt, /unjudged/);
  assert.match(prompt, /不要输出 checklistFindings、missItemIds/);
  assert.match(prompt, /不相关清单项不评判/);
  assert.match(prompt, /明显不适用于本次招标类型、采购类别或评审方式的清单项，只把 itemId 放入 skippedItemIds/);
  assert.match(prompt, /公开招标\/邀请招标文件的“竞争性谈判\/磋商适用情形”“单一来源适用情形”“直接采购适用情形”“询比价\/竞价条件”类清单项必须全部放入 skippedItemIds/);
  assert.match(prompt, /不得写“采用公开招标却套用单一来源\/直接采购条款”之类判定/);
  assert.match(prompt, /无法确定是否相关时不要跳过，纳入核验/);
  assert.match(prompt, /未列入 skippedItemIds、violations、unjudged 的清单项，视为已核验且未发现违规\/风险/);
  assert.match(prompt, /原文符合清单要求、未发现风险的.*一律不要输出/);
  assert.match(prompt, /不要调用 inloe_project_query、inloe_document_parse、todo_write/);
  assert.match(prompt, /inloe_result_submit/);
  assert.doesNotMatch(prompt, /inloe_project_query 查询项目/);
});

test('tender check prompt requires independent general logic validation with multi-point evidence', () => {
  const prompt = buildTenderCheckPrompt({
    task,
    fileId: 'file_1',
    docText: '商务分30分，技术分50分，满分100分',
    requirements: '按清单检查',
    checklist,
  });
  assert.match(prompt, /logicIssues/);
  assert.match(prompt, /独立完成全文一般逻辑校验/);
  assert.match(prompt, /商务分、技术分、价格分、资信分等各大项满分相加是否等于总分/);
  assert.match(prompt, /商务分30分、技术分50分，满分100分且无其他分项/);
  assert.match(prompt, /商务部分47分.*6\+5\+6\+30=47/);
  assert.match(prompt, /不得误报“未预留独立价格分”或“合计不足100分”/);
  assert.match(prompt, /不召开投标预备会.*与保留澄清\/修改顺延条款可以并存/);
  assert.match(prompt, /前后表述矛盾/);
  assert.match(prompt, /开标时间早于投标截止时间/);
  assert.match(prompt, /同一事实若已写入 violations，不要重复写入 logicIssues/);
  assert.match(prompt, /未发现时 logicIssues 必须返回空数组 \[\]/);
  assert.match(prompt, /至少两处互相矛盾的原文短句/);
  assert.match(prompt, /status、summary、tenderProfile、skippedItemIds、violations、unjudged、logicIssues 七个字段/);
});

test('tender check tasks use only result submit tool and require bid-analysis', () => {
  assert.equal(assertTaskProfile('BID_TENDER_CHECK', 'bid-analysis'), true);
  assert.throws(() => assertTaskProfile('BID_TENDER_CHECK', 'credit-match'), /bid-analysis/);
  assert.deepEqual(resolveToolAllowlist(null, 'bid-analysis', 'BID_TENDER_CHECK'), ['inloe_result_submit']);
  assert.throws(
    () => resolveToolAllowlist(['inloe_project_query'], 'bid-analysis', 'BID_TENDER_CHECK'),
    /白名单/,
  );
  assert.deepEqual(resolveToolAllowlist(null, 'bid-analysis', 'BID_DOCUMENT_ANALYSIS'), [
    'inloe_project_query',
    'inloe_document_parse',
    'inloe_result_submit',
  ]);
});
