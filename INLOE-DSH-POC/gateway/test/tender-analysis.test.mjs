import test from 'node:test';
import assert from 'node:assert/strict';
import {
  TENDER_SCHEMA_VERSION,
  normalizeTenderAnalysis,
  parseAnalysisJson,
} from '../src/results/tenderAnalysis.mjs';

test('normalizes a structured tender analysis and clamps fields', () => {
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      summary: '可解析',
      overview: { projectName: '全民营销服务', locations: ['天津北辰', '天津东丽'] },
      qualifications: [
        {
          category: '资质',
          requirement: '具备独立法人资格',
          mandatory: '是',
          disqualifying: true,
          confidence: '高可信',
          evidence: { clause: '2.5.3.1', page: 3, content: '任意一项不合格为无效投标' },
        },
        { requirement: '   ' },
      ],
      scoring: {
        method: '综合评分法',
        totalScore: '100 分',
        priceWeight: '30分',
        items: [
          { item: '税源地', maxScore: '10分', criteria: '天津当地缴纳个税', confidence: 80 },
        ],
      },
      risks: [{ description: '资格审查不合格即废标', type: '废标' }],
      clarifications: [{ question: '付款节点？', reason: '原文缺失' }],
    },
    { task: { taskId: 'task_1', agentProfile: 'bid-analysis' } },
  );

  assert.equal(result.schemaVersion, TENDER_SCHEMA_VERSION);
  assert.equal(result.status, 'succeeded');
  assert.equal(result.overview.locations, '天津北辰；天津东丽');
  assert.equal(result.qualifications.length, 1);
  assert.equal(result.qualifications[0].mandatory, true);
  assert.equal(result.qualifications[0].disqualifying, true);
  assert.equal(result.qualifications[0].confidence, 0.85);
  assert.equal(result.qualifications[0].evidence.section, '2.5.3.1');
  assert.equal(result.qualifications[0].evidence.page, '3');
  assert.equal(result.qualifications[0].evidence.quote, '任意一项不合格为无效投标');
  assert.equal(result.scoring.totalScore, 100);
  assert.equal(result.scoring.priceWeight, 30);
  assert.equal(result.scoring.items[0].maxScore, 10);
  assert.equal(result.scoring.items[0].confidence, 0.8);
  assert.equal(result.risks.length, 1);
  assert.equal(result.clarifications.length, 1);
  assert.equal(result.taskId, 'task_1');
});

test('maps legacy clauses to qualifications', () => {
  const result = normalizeTenderAnalysis({
    status: 'succeeded',
    summary: '旧版结果',
    clauses: [
      { clause: '1.1', page: 2, content: '须具备市政公用工程一级资质', confidence: '存疑' },
    ],
  });
  assert.equal(result.qualifications.length, 1);
  assert.equal(result.qualifications[0].requirement, '须具备市政公用工程一级资质');
  assert.equal(result.qualifications[0].mandatory, true);
  assert.equal(result.qualifications[0].evidence.section, '1.1');
  assert.equal(result.qualifications[0].confidence, 0.4);
});

test('keeps failed status and drops business sections', () => {
  const result = normalizeTenderAnalysis({
    status: 'failed',
    errorCode: 'DOC_UNREADABLE',
    summary: '扫描件无法提取文本',
    qualifications: [{ requirement: '不应保留' }],
  });
  assert.equal(result.status, 'failed');
  assert.equal(result.errorCode, 'DOC_UNREADABLE');
  assert.equal(result.qualifications.length, 0);
  assert.equal(result.summary, '扫描件无法提取文本');
});

test('parses fenced JSON from assistant text', () => {
  const parsed = parseAnalysisJson('结论如下：\n```json\n{"status":"succeeded","qualifications":[{"requirement":"资质"}]}\n```\n');
  assert.equal(parsed.status, 'succeeded');
  assert.equal(parsed.qualifications.length, 1);
});

test('computes checklist coverage from snapshot and ignores unknown ids', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 2,
    items: [
      { itemId: 'ani_1', group: '禁止情形', clause: '1.4.3（1）', content: '利害关系', consequence: '禁止投标' },
      { itemId: 'ani_2', group: '禁止情形', clause: '1.4.3（2）', content: '同一负责人', consequence: '禁止投标' },
      { itemId: 'ani_3', group: '符合性审查', clause: '（1）', content: '缺少公章', consequence: '否决投标' },
    ],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      checklistFindings: [
        { itemId: 'ani_1', verdict: 'hit', evidence: { quote: '与招标人存在利害关系' } },
        { itemId: 'ani_2', verdict: '未命中' },
        { itemId: 'ani_3', verdict: 'na', note: '询价文件无评分办法' },
        { itemId: 'ani_unknown', verdict: 'hit' },
      ],
    },
    { task: { taskId: 'task_1', input: { checklist } } },
  );

  assert.equal(result.checklist.profileId, 'ann_default');
  assert.equal(result.checklist.version, 2);
  assert.equal(result.checklist.total, 3);
  assert.equal(result.checklist.covered, 1);
  assert.equal(result.checklist.missed, 1);
  assert.equal(result.checklist.notApplicable, 1);
  assert.equal(result.checklist.unjudged, 0);
  assert.equal(result.checklist.coverageRate, 0.333);
  assert.equal(result.checklist.needsManualReview, true);
  assert.equal(result.checklist.findings[0].verdict, 'hit');
  assert.equal(result.checklist.findings[0].evidence.quote, '与招标人存在利害关系');
  assert.equal(result.checklist.findings[2].note, '询价文件无评分办法');
});

test('counts missing findings as unjudged instead of covered', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 1,
    items: [
      { itemId: 'ani_1', content: 'a' },
      { itemId: 'ani_2', content: 'b' },
    ],
  };
  const result = normalizeTenderAnalysis(
    { status: 'succeeded', checklistFindings: [] },
    { task: { input: { checklist } } },
  );
  assert.equal(result.checklist.covered, 0);
  assert.equal(result.checklist.unjudged, 2);
  assert.equal(result.checklist.coverageRate, 0);
});

test('excludes skipped irrelevant items and supports compact miss ids plus tender profile', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 2,
    items: [
      { itemId: 'ani_1', group: '资格要求', content: '利害关系' },
      { itemId: 'ani_2', group: '评标办法', content: '评标委员会' },
      { itemId: 'ani_3', group: '资格要求', content: '同一负责人' },
      { itemId: 'ani_4', group: '项目需求', content: '特定品牌' },
    ],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      tenderProfile: {
        tenderType: '询价',
        procurementCategory: '货物',
        evaluationMethod: '无评标办法',
        projectName: '办公设备采购',
        matchingBasis: '按询价货物类筛选，跳过评标办法类清单',
      },
      skippedItemIds: ['ani_2', 'ani_unknown'],
      missItemIds: ['ani_3'],
      checklistFindings: [
        { itemId: 'ani_1', verdict: 'hit', note: '存在利害关系', evidence: { quote: '与招标人存在利害关系' } },
        { itemId: 'ani_4', verdict: 'unjudged', note: '原文未提供技术参数' },
      ],
    },
    { task: { taskId: 'task_1', taskType: 'BID_TENDER_CHECK', input: { checklist } } },
  );

  assert.equal(result.checklist.total, 3);
  assert.equal(result.checklist.sourceTotal, 4);
  assert.equal(result.checklist.skipped, 1);
  assert.deepEqual(result.checklist.skippedItemIds, ['ani_2']);
  assert.equal(result.checklist.covered, 1);
  assert.equal(result.checklist.missed, 1);
  assert.equal(result.checklist.unjudged, 1);
  assert.deepEqual(result.checklist.findings.map((f) => [f.itemId, f.verdict]), [
    ['ani_1', 'hit'],
    ['ani_3', 'miss'],
    ['ani_4', 'unjudged'],
  ]);
  assert.equal(result.checklist.findings[1].note, '');
  assert.equal(result.checklist.findings[2].note, '原文未提供技术参数');
  assert.equal(result.checklist.tenderProfile.tenderType, '询价');
  assert.equal(result.checklist.tenderProfile.procurementCategory, '货物');
  assert.equal(result.checklist.tenderProfile.evaluationMethod, '无评标办法');
});

test('tender check defaults omitted relevant items to miss while excluding skipped items', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 2,
    items: [
      { itemId: 'ani_1', group: '资格要求', content: '利害关系' },
      { itemId: 'ani_2', group: '评标办法', content: '评标委员会' },
      { itemId: 'ani_3', group: '合同条款', content: '付款比例' },
      { itemId: 'ani_4', group: '资格要求', content: '同一负责人' },
    ],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      tenderProfile: { tenderType: '询价', procurementCategory: '货物' },
      skippedItemIds: ['ani_2'],
      checklistFindings: [
        { itemId: 'ani_1', verdict: 'hit', note: '存在利害关系', evidence: { quote: '与招标人存在利害关系' } },
        { itemId: 'ani_3', verdict: 'unjudged', note: '未提供付款条款' },
      ],
    },
    { task: { taskId: 'task_1', taskType: 'BID_TENDER_CHECK', input: { checklist } } },
  );

  assert.equal(result.checklist.sourceTotal, 4);
  assert.equal(result.checklist.total, 3);
  assert.equal(result.checklist.skipped, 1);
  assert.deepEqual(result.checklist.skippedItemIds, ['ani_2']);
  assert.equal(result.checklist.covered, 1);
  assert.equal(result.checklist.unjudged, 1);
  assert.equal(result.checklist.missed, 1);
  assert.deepEqual(result.checklist.findings.map((f) => [f.itemId, f.verdict]), [
    ['ani_1', 'hit'],
    ['ani_3', 'unjudged'],
    ['ani_4', 'miss'],
  ]);
  assert.equal(result.checklist.findings[1].note, '未提供付款条款');
});

test('tender check reads violations and unjudged arrays with default miss for omitted items', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 2,
    items: [
      { itemId: 'ani_1', group: '资格要求', content: '利害关系' },
      { itemId: 'ani_2', group: '评标办法', content: '评标委员会' },
      { itemId: 'ani_3', group: '合同条款', content: '付款比例' },
      { itemId: 'ani_4', group: '资格要求', content: '同一负责人' },
    ],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      tenderProfile: { tenderType: '询价', procurementCategory: '货物' },
      skippedItemIds: ['ani_2'],
      violations: [
        { itemId: 'ani_1', note: '存在利害关系', evidence: { quote: '与招标人存在利害关系' } },
      ],
      unjudged: [
        { itemId: 'ani_3', note: '原文未载明付款比例' },
      ],
    },
    { task: { taskId: 'task_1', taskType: 'BID_TENDER_CHECK', input: { checklist } } },
  );

  assert.equal(result.checklist.total, 3);
  assert.equal(result.checklist.skipped, 1);
  assert.deepEqual(result.checklist.findings.map((f) => [f.itemId, f.verdict]), [
    ['ani_1', 'hit'],
    ['ani_3', 'unjudged'],
    ['ani_4', 'miss'],
  ]);
  assert.equal(result.checklist.findings[0].note, '存在利害关系');
  assert.equal(result.checklist.findings[0].evidence.quote, '与招标人存在利害关系');
  assert.equal(result.checklist.findings[1].note, '原文未载明付款比例');
});

test('skips procurement-method-specific checklist items that do not match tender type', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 2,
    items: [
      { itemId: 'ani_1', group: '合规-采购方式', clause: '1.4.3', content: '竞争性谈判/磋商适用情形不符合规定' },
      { itemId: 'ani_2', group: '合规-采购方式', clause: '1.4.4', content: '单一来源适用情形不符合规定' },
      { itemId: 'ani_3', group: '合规-采购方式', clause: '1.4.5', content: '直接采购适用情形不符合规定' },
      { itemId: 'ani_4', group: '合规-采购方式', clause: '1.4.6', content: '询比价/竞价条件不满足仍采用' },
      { itemId: 'ani_5', group: '合规-采购方式', clause: '1.4.1', content: '应公开招标却采用其他方式规避' },
    ],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      tenderProfile: { tenderType: '公开招标（框架协议）', procurementCategory: '服务' },
      skippedItemIds: [],
      violations: [
        { itemId: 'ani_1', note: '采用公开竞争性招标却套用竞争性谈判法定情形条款' },
        { itemId: 'ani_2', note: '采用公开招标却套用单一来源法定情形条款' },
        { itemId: 'ani_3', note: '采用公开招标却套用直接采购法定情形条款' },
        { itemId: 'ani_4', note: '采用公开招标却套用询比价条款' },
        { itemId: 'ani_5', note: '应公开招标却采用其他方式规避' },
      ],
    },
    { task: { taskId: 'task_1', taskType: 'BID_TENDER_CHECK', input: { checklist } } },
  );

  assert.equal(result.checklist.sourceTotal, 5);
  assert.equal(result.checklist.total, 1);
  assert.equal(result.checklist.skipped, 4);
  assert.deepEqual(result.checklist.skippedItemIds, ['ani_1', 'ani_2', 'ani_3', 'ani_4']);
  assert.deepEqual(result.checklist.findings.map((f) => [f.itemId, f.verdict]), [['ani_5', 'hit']]);
});

test('keeps single-source method items when tender type is single source', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 2,
    items: [
      { itemId: 'ani_1', group: '合规-采购方式', clause: '1.4.3', content: '竞争性谈判/磋商适用情形不符合规定' },
      { itemId: 'ani_2', group: '合规-采购方式', clause: '1.4.4', content: '单一来源适用情形不符合规定' },
    ],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      tenderProfile: { tenderType: '单一来源', procurementCategory: '服务' },
      violations: [{ itemId: 'ani_2', note: '未履行决策程序' }],
    },
    { task: { taskId: 'task_1', taskType: 'BID_TENDER_CHECK', input: { checklist } } },
  );

  assert.equal(result.checklist.skipped, 1);
  assert.deepEqual(result.checklist.skippedItemIds, ['ani_1']);
  assert.deepEqual(result.checklist.findings.map((f) => [f.itemId, f.verdict]), [['ani_2', 'hit']]);
});

test('checklist is null when task has no snapshot', () => {
  const result = normalizeTenderAnalysis({ status: 'succeeded' }, { task: { taskId: 't' } });
  assert.equal(result.checklist, null);
});

test('returns null for non-JSON assistant text', () => {
  assert.equal(parseAnalysisJson('无法解析该文件'), null);
});

const SOURCE = `第二章 投标人资格要求
2.1 投标人须具备市政公用工程施工总承包一级及以上资质，并具有有效的安全生产许可证。
2.2 近三年应完成 2 项污水处理工程业绩。
评标办法：技术标满分 70 分，商务标满分 30 分。`;

test('verifies evidence against source, merges duplicates and penalizes unverified items', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 1,
    items: [{ itemId: 'ani_1', content: '技术标分值', consequence: '评分错误' }],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      qualifications: [
        {
          requirement: '具备市政公用工程施工总承包一级资质',
          mandatory: false,
          confidence: 0.9,
          evidence: { section: '2.1', quote: '投标人须具备市政公用工程施工总承包一级及以上资质' },
        },
        {
          requirement: '具备市政公用工程施工总承包一级资质',
          mandatory: true,
          confidence: 0.7,
          evidence: { section: '2.1', quote: '安全生产许可证' },
        },
        {
          requirement: '须提供 ISO9001 认证',
          confidence: 0.8,
          evidence: { section: '2.3', quote: '投标人须提供 ISO9001 质量管理体系认证' },
        },
      ],
      keyTerms: [{ term: '投标保证金', value: '80 万元', evidence: { quote: '投标保证金 80 万元' } }],
      risks: [{ description: '技术标满分 70 分', confidence: 0.5, evidence: { section: '评标办法' } }],
      checklistFindings: [
        { itemId: 'ani_1', verdict: 'hit', evidence: { quote: '技术标满分 70 分' } },
      ],
    },
    { task: { taskId: 'task_1', input: { checklist } }, sourceText: SOURCE },
  );

  assert.equal(result.qualifications.length, 2);
  assert.equal(result.qualifications[0].mandatory, true);
  assert.equal(result.qualifications[0].confidence, 0.9);
  assert.equal(result.qualifications[0].evidence.verified, true);
  assert.equal(result.qualifications[0].evidence.match, 'quote');
  assert.equal(result.qualifications[1].evidence.verified, false);
  assert.equal(result.qualifications[1].confidence, 0.4);

  assert.equal(result.risks[0].evidence.verified, true);
  assert.equal(result.risks[0].evidence.match, 'requirement');
  assert.equal(result.risks[0].evidence.quote, '技术标满分 70 分');

  assert.equal(result.checklist.findings[0].evidence.verified, true);
  assert.equal(result.quality.sourceChecked, true);
  assert.equal(result.quality.duplicatesRemoved.qualifications, 1);
  assert.deepEqual(result.quality.evidence, { total: 5, verified: 3, unverified: 2, recovered: 1 });
});

test('deduplicates without evidence fields when source is unavailable', () => {
  const result = normalizeTenderAnalysis({
    status: 'succeeded',
    risks: [
      { description: '未按格式提交', confidence: 0.6 },
      { description: '未按格式提交 ', confidence: 0.5 },
    ],
  });
  assert.equal(result.risks.length, 1);
  assert.equal(result.risks[0].confidence, 0.6);
  assert.equal(result.risks[0].evidence.verified, undefined);
  assert.equal(result.quality.sourceChecked, false);
  assert.equal(result.quality.evidence, undefined);
  assert.equal(result.quality.duplicatesRemoved.risks, 1);
});

test('normalizes general logic issues with multi-point evidence and severity', () => {
  const result = normalizeTenderAnalysis({
    status: 'succeeded',
    logicIssues: [
      {
        type: '分值合计',
        severity: '严重',
        title: '商务分与技术分合计不足100分',
        description: '商务分30分，技术分50分，合计80分，与总分100分不符。',
        basis: '各分项满分之和应等于总分100分',
        evidence: [
          { section: '第三章 评分办法', page: 18, quote: '商务分30分，技术分50分，满分100分' },
          { section: '评分表', quote: '价格分另计' },
        ],
        suggestion: '核对各大项分值并补足至100分',
      },
      {
        title: '商务分与技术分合计不足100分', // duplicate title is dropped
        description: '重复条目',
      },
      {
        type: '前后矛盾',
        severity: '提示',
        title: '工期前后不一致',
        description: '投标人须知写30日历天，合同条款写60日历天',
        evidence: { section: '合同条款', page: '25', quote: '工期60日历天' },
      },
      { title: '   ', description: '' },
    ],
  });

  assert.equal(result.logicIssues.length, 2);
  assert.deepEqual(result.logicIssues[0], {
    id: 'L1',
    type: '分值合计',
    severity: '🟠严重',
    title: '商务分与技术分合计不足100分',
    description: '商务分30分，技术分50分，合计80分，与总分100分不符。',
    basis: '各分项满分之和应等于总分100分',
    suggestion: '核对各大项分值并补足至100分',
    evidence: [
      { section: '第三章 评分办法', page: '18', quote: '商务分30分，技术分50分，满分100分' },
      { section: '评分表', page: '', quote: '价格分另计' },
    ],
  });
  assert.equal(result.logicIssues[1].severity, '🟢建议');
  assert.deepEqual(result.logicIssues[1].evidence, [
    { section: '合同条款', page: '25', quote: '工期60日历天' },
  ]);
});

test('defaults logic issues to empty and clears them on failed status', () => {
  const normal = normalizeTenderAnalysis({ status: 'succeeded', summary: 'ok' });
  assert.deepEqual(normal.logicIssues, []);

  const failed = normalizeTenderAnalysis({
    status: 'failed',
    summary: '失败',
    logicIssues: [{ title: '不应保留', description: '失败任务不保留逻辑问题' }],
  });
  assert.deepEqual(failed.logicIssues, []);

  const alias = normalizeTenderAnalysis({
    status: 'succeeded',
    generalLogicIssues: [{ title: '别名兼容', description: '兼容 generalLogicIssues', severity: 'critical' }],
  });
  assert.equal(alias.logicIssues[0].title, '别名兼容');
  assert.equal(alias.logicIssues[0].severity, '🔴致命');
});
