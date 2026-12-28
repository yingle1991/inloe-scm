/**
 * OpenAPI 契约漂移测试
 * 目的：接口/状态/事件变动时，docs/openapi.json 必须同步，否则测试失败。
 * 零依赖：自实现 $ref 解析与最小 JSON Schema 校验（只覆盖契约用到的关键字）。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { S } from '../src/stateMachine.mjs';
import { normalizeTenderAnalysis } from '../src/results/tenderAnalysis.mjs';

const SPEC_URL = new URL('../../docs/openapi.json', import.meta.url);

// 与 server.mjs / TaskController 的路由表一一对应；新增路由时同步维护
const EXPECTED_OPERATIONS = [
  'get /healthz',
  'get /readyz',
  'get /metrics',
  'post /internal/files',
  'post /internal/agent/tasks',
  'get /internal/agent/tasks/{taskId}',
  'post /internal/agent/tasks/{taskId}/cancel',
  'post /internal/agent/tasks/{taskId}/approve',
  'get /internal/agent/tasks/{taskId}/events',
  'get /internal/agent/tasks/{taskId}/thinking',
  'get /internal/agent/sessions/{sessionId}',
  'get /internal/agent/approvals',
  'get /internal/agent/profiles',
  'get /internal/agent/profiles/{agentProfile}/skills',
  'post /internal/agent/profiles/{agentProfile}/skills',
  'put /internal/agent/profiles/{agentProfile}/skills/{skillId}',
  'post /internal/agent/profiles/{agentProfile}/skills/{skillId}/reset',
  'delete /internal/agent/profiles/{agentProfile}/skills/{skillId}',
  'get /internal/agent/profiles/{agentProfile}/skills/export',
  'post /internal/agent/profiles/{agentProfile}/skills/import',
  'get /internal/agent/profiles/{agentProfile}/skills/versions',
  'post /internal/agent/profiles/{agentProfile}/skills/versions/{versionId}/restore',
  'get /internal/agent/profiles/{agentProfile}/skills/usage',
  'get /internal/bid/tools/schema',
  'post /internal/bid/tools/{toolName}',
  'post /internal/auth/verify',
  'get /api/auth/me',
  'get /api/auth/csrf',
  'post /api/auth/login',
  'post /api/auth/token/login',
  'post /api/auth/token/verify',
  'post /api/auth/token/logout',
  'get /api/tasks',
  'post /api/tasks',
  'get /api/tasks/{taskId}',
  'get /api/tasks/{taskId}/result',
  'get /api/tasks/{taskId}/result/coverage.csv',
  'post /api/tasks/{taskId}/approve',
  'post /api/tasks/{taskId}/cancel',
  'get /api/audit',
  'get /api/audit/export',
  'get /api/approvals',
  'post /api/files/presign',
  'post /api/files/{fileId}/complete',
  'get /api/files/{fileId}',
  'get /api/annotations',
  'post /api/annotations',
  'post /api/annotations/import',
  'get /api/annotations/project-bindings/{projectId}',
  'put /api/annotations/project-bindings/{projectId}',
  'delete /api/annotations/project-bindings/{projectId}',
  'get /api/annotations/{profileId}',
  'put /api/annotations/{profileId}',
  'patch /api/annotations/{profileId}/status',
  'post /api/annotations/{profileId}/default',
  'delete /api/annotations/{profileId}/default',
  'get /api/annotations/{profileId}/items',
  'put /api/annotations/{profileId}/items',
  'post /api/annotations/{profileId}/publish',
  'get /api/annotations/{profileId}/versions',
  'get /api/annotations/{profileId}/versions/{versionNo}',
  'post /api/annotations/{profileId}/versions/{versionNo}/approve',
  'post /api/annotations/{profileId}/versions/{versionNo}/reject',
  'post /api/annotations/{profileId}/versions/{versionNo}/restore',
  'get /api/annotations/{profileId}/export',
  'get /api/model-providers',
  'put /api/model-providers/{providerId}',
  'delete /api/model-providers/{providerId}',
  'post /api/model-providers/{providerId}/default',
  'post /api/model-providers/{providerId}/fallback',
  'post /api/model-providers/test',
  'get /api/knowledge-bases',
  'get /api/digital-employees',
  'get /api/digital-employees/{agentProfile}/skills',
  'post /api/digital-employees/{agentProfile}/skills',
  'put /api/digital-employees/{agentProfile}/skills/{skillId}',
  'post /api/digital-employees/{agentProfile}/skills/{skillId}/reset',
  'delete /api/digital-employees/{agentProfile}/skills/{skillId}',
  'get /api/digital-employees/{agentProfile}/skills/export',
  'post /api/digital-employees/{agentProfile}/skills/import',
  'get /api/digital-employees/{agentProfile}/skills/versions',
  'post /api/digital-employees/{agentProfile}/skills/versions/{versionId}/restore',
  'get /api/digital-employees/{agentProfile}/skills/usage',
  'post /api/knowledge-bases/query',
  'get /api/bid-eval-flows/definition',
  'get /api/bid-eval-flows/templates',
  'post /api/bid-eval-flows/templates',
  'get /api/bid-eval-flows/templates/{templateId}',
  'get /api/bid-eval-flows',
  'post /api/bid-eval-flows',
  'get /api/bid-eval-flows/{flowId}',
  'post /api/bid-eval-flows/{flowId}/rubric/confirm',
  'post /api/bid-eval-flows/{flowId}/cancel',
  'get /api/bid-eval-flows/{flowId}/report',
  'get /api/ask/context',
  'get /api/ask/conversations',
  'post /api/ask/conversations',
  'get /api/ask/conversations/{conversationId}',
  'delete /api/ask/conversations/{conversationId}',
  'post /api/ask/conversations/{conversationId}/messages',
  'get /api/bid/artifacts/{artifactId}',
  'get /api/videos',
  'post /api/videos/uploads',
  'get /api/videos/search',
  'get /api/videos/{assetId}',
  'patch /api/videos/{assetId}',
  'delete /api/videos/{assetId}',
  'post /api/videos/{assetId}/complete',
  'post /api/videos/{assetId}/reprocess',
  'post /api/videos/{assetId}/subtitle/uploads',
  'post /api/videos/{assetId}/subtitle/complete',
  'put /api/videos/{assetId}/analysis',
  'post /api/videos/{assetId}/analysis/confirm',
  'post /api/videos/{assetId}/kb-sync',
  'get /api/videos/{assetId}/kb-sync/{syncId}',
  'post /api/videos/{assetId}/qa',
  'get /api/most-notices',
  'get /api/most-notices/stats',
  'get /api/most-notices/schedule',
  'put /api/most-notices/schedule',
  'post /api/most-notices/crawl',
  'get /api/most-notices/runs',
  'get /api/most-notices/{id}',
  'get /api/notice-sites',
  'get /api/notice-sites/overview',
  'put /api/notice-sites/{id}',
  'post /api/notice-sites/{id}/crawl',
  'post /api/notice-sites/crawl',
  'get /api/notice-sites/runs',
  'get /api/notice-sites/articles',
  'get /api/notice-sites/articles/{id}',
  'post /api/notice-sites/articles/push',
  'get /api/notice-sites/articles/push/status',
  'get /api/notice-sites/push/config',
  'put /api/notice-sites/push/config',
  'post /api/notice-sites/push/targets',
  'put /api/notice-sites/push/targets/{id}',
  'delete /api/notice-sites/push/targets/{id}',
  'get /api/notice-sites/schedule',
  'put /api/notice-sites/schedule',
];

const EVENT_TYPES = [
  'TASK_STATE_CHANGED',
  'AGENT_STEP_STARTED',
  'AGENT_STEP_ENDED',
  'AGENT_THINKING',
  'TOOL_CALL_STARTED',
  'TOOL_CALL_ENDED',
  'APPROVAL_REQUIRED',
  'APPROVAL_RESOLVED',
  'RESULT_READY',
  'ERROR_RAISED',
];

const spec = JSON.parse(await readFile(SPEC_URL, 'utf8'));
const METHODS = ['get', 'post', 'put', 'patch', 'delete'];
const operations = [];
for (const [path, item] of Object.entries(spec.paths)) {
  for (const [method, op] of Object.entries(item)) {
    if (METHODS.includes(method)) operations.push({ path, method, op });
  }
}

function specRoutes(target) {
  const routes = [];
  for (const [path, item] of Object.entries(target.paths)) {
    for (const method of Object.keys(item)) {
      if (METHODS.includes(method)) routes.push(`${method} ${path}`);
    }
  }
  return routes.sort();
}

const normalizePath = (path) => path.replace(/\{[^}]+\}/g, '{}');
const routeKey = (method, path) => `${method.toLowerCase()} ${normalizePath(path)}`;

// 网关路由：字面量路径 + p.match(/^...$/) 正则路径
function gatewayRoutes(source) {
  const routes = new Set();
  for (const m of source.matchAll(/if \(req\.method === '([A-Z]+)' && p === '([^']+)'\)/g)) {
    routes.add(routeKey(m[1], m[2]));
  }
  for (const m of source.matchAll(/p\.match\(\/\^([^\n]+?)\$\/\);?\s*if \(req\.method === '([A-Z]+)' && m\)/g)) {
    const path = m[1].replace(/\\\//g, '/').replace(/\(\[\^\/\]\+\)/g, '{}');
    routes.add(routeKey(m[2], path));
  }
  // 行业方案 Skill 维护：同一组正则按 skillId/isReset 与 req.method 分发
  if (source.includes('p.match(/^\\/internal\\/agent\\/profiles\\/([^/]+)\\/skills')) {
    for (const [method, path] of [
      ['GET', '/internal/agent/profiles/{}/skills'],
      ['POST', '/internal/agent/profiles/{}/skills'],
      ['PUT', '/internal/agent/profiles/{}/skills/{}'],
      ['DELETE', '/internal/agent/profiles/{}/skills/{}'],
      ['POST', '/internal/agent/profiles/{}/skills/{}/reset'],
    ]) routes.add(routeKey(method, path));
  }
  // 数字员工 Skill 包导入导出/版本历史/使用观测：同一组正则按 action/version 与 req.method 分发
  if (source.includes('/^\\/internal\\/agent\\/profiles\\/([^/]+)\\/skills\\/(?:(export|import|versions|usage)|versions\\/(\\d+)\\/restore)$/')) {
    for (const [method, path] of [
      ['GET', '/internal/agent/profiles/{}/skills/export'],
      ['POST', '/internal/agent/profiles/{}/skills/import'],
      ['GET', '/internal/agent/profiles/{}/skills/versions'],
      ['POST', '/internal/agent/profiles/{}/skills/versions/{}/restore'],
      ['GET', '/internal/agent/profiles/{}/skills/usage'],
    ]) routes.add(routeKey(method, path));
  }
  return routes;
}

// Java 路由：api 包内类级 @RequestMapping 前缀 + 方法级 @XxxMapping
async function javaRoutes() {
  const dir = new URL('../../api/src/main/java/com/inloe/poc/', import.meta.url);
  const routes = new Set();
  for (const file of await readdir(dir, { recursive: true })) {
    if (!file.endsWith('.java')) continue;
    const source = await readFile(new URL(file, dir), 'utf8');
    if (!source.includes('@RestController')) continue;
    const base = source.match(/@RequestMapping\("([^"]*)"\)/)?.[1] ?? '';
    for (const m of source.matchAll(/@(Get|Post|Put|Delete|Patch)Mapping(?:\(\s*(?:value\s*=\s*)?"([^"]*)"\s*\))?/g)) {
      const path = `${base}${m[2] ?? ''}`.replace(/\/+/g, '/') || '/';
      // 网关内部路由由 Node 实现，不在 Java 源码里；Java 的业务接口与内部通道（/internal/**）都要与契约对齐
      if (path.startsWith('/api') || path.startsWith('/internal/')) routes.add(routeKey(m[1], path));
    }
  }
  return routes;
}

function resolveRef(ref) {
  assert.ok(ref.startsWith('#/'), `仅支持本地 $ref：${ref}`);
  return ref
    .slice(2)
    .split('/')
    .reduce((node, key) => node[key], spec);
}

function validate(schema, value, at, errors) {
  if (schema === true || schema == null) return;
  if (schema.$ref) return validate(resolveRef(schema.$ref), value, at, errors);
  if (value === null) {
    if (schema.nullable !== true) errors.push(`${at}: 不允许 null`);
    return;
  }
  if (schema.allOf) for (const sub of schema.allOf) validate(sub, value, at, errors);
  const type = schema.type;
  if (type === 'object') {
    if (typeof value !== 'object' || Array.isArray(value)) {
      errors.push(`${at}: 应为 object`);
      return;
    }
    for (const key of schema.required ?? []) {
      if (!(key in value)) errors.push(`${at}: 缺少必填字段 ${key}`);
    }
    for (const [key, child] of Object.entries(value)) {
      if (schema.properties?.[key]) validate(schema.properties[key], child, `${at}.${key}`, errors);
      else if (schema.additionalProperties && typeof schema.additionalProperties === 'object') {
        validate(schema.additionalProperties, child, `${at}.${key}`, errors);
      }
    }
    return;
  }
  if (type === 'array') {
    if (!Array.isArray(value)) {
      errors.push(`${at}: 应为 array`);
      return;
    }
    value.forEach((item, i) => validate(schema.items, item, `${at}[${i}]`, errors));
    return;
  }
  if (type === 'integer' && !Number.isInteger(value)) errors.push(`${at}: 应为 integer`);
  if (type === 'number' && typeof value !== 'number') errors.push(`${at}: 应为 number`);
  if (type === 'string' && typeof value !== 'string') errors.push(`${at}: 应为 string`);
  if (type === 'boolean' && typeof value !== 'boolean') errors.push(`${at}: 应为 boolean`);
  if (schema.enum && !schema.enum.includes(value)) errors.push(`${at}: ${JSON.stringify(value)} 不在枚举内`);
}

function collectRefs(node, out = []) {
  if (Array.isArray(node)) node.forEach((n) => collectRefs(n, out));
  else if (node && typeof node === 'object') {
    if (typeof node.$ref === 'string') out.push(node.$ref);
    Object.values(node).forEach((n) => collectRefs(n, out));
  }
  return out;
}

test('OpenAPI：文档合法、$ref 可解析、operationId 唯一', () => {
  assert.match(spec.openapi, /^3\.0\.\d+$/);
  assert.ok(spec.info?.title && spec.info?.version);
  assert.match(spec.info.version, /^1\.\d+\.\d+$/, 'v1 契约版本须为 1.x.y');
  for (const ref of new Set(collectRefs(spec))) {
    assert.doesNotThrow(() => resolveRef(ref), `$ref 不可解析：${ref}`);
  }
  for (const { path, op } of operations) {
    assert.ok(op.operationId, `${path} 缺少 operationId`);
    assert.ok(op.summary, `${op.operationId} 缺少 summary`);
    assert.ok(op.responses && Object.keys(op.responses).length > 0, `${op.operationId} 缺少 responses`);
    const tags = new Set((spec.tags ?? []).map((t) => t.name));
    for (const tag of op.tags ?? []) assert.ok(tags.has(tag), `${op.operationId} 引用了未声明 tag：${tag}`);
  }
  const ids = operations.map(({ op }) => op.operationId);
  assert.equal(new Set(ids).size, ids.length, 'operationId 重复');
});

test('OpenAPI：网关与 Java 路由全覆盖，无未声明残留', () => {
  assert.deepEqual(specRoutes(spec), [...EXPECTED_OPERATIONS].sort());
});

test('OpenAPI：契约路由与网关/Java 源码双向一致', async () => {
  const serverSource = await readFile(new URL('../src/server.mjs', import.meta.url), 'utf8');
  const declared = new Set([...gatewayRoutes(serverSource), ...(await javaRoutes())]);
  const contract = new Set(operations.map(({ path, method }) => routeKey(method, path)));
  const missing = [...contract].filter((key) => !declared.has(key)).sort();
  const undocumented = [...declared].filter((key) => !contract.has(key)).sort();
  assert.deepEqual(missing, [], '契约路由在源码中未实现');
  assert.deepEqual(undocumented, [], '源码路由未写入契约');
});

test('OpenAPI：错误响应统一为 ErrorResponse', () => {
  // readyz 的 503 是就绪状态体，不是错误体；healthz/metrics 只有 200（存储异常也以注释暴露）。
  const exempt = new Set(['get /healthz', 'get /readyz', 'get /metrics']);
  const problems = [];
  for (const { path, method, op } of operations) {
    if (exempt.has(`${method} ${path}`)) continue;
    const errors = Object.entries(op.responses).filter(([code]) => !code.startsWith('2'));
    if (!errors.length) {
      problems.push(`${method} ${path}: 未声明任何错误响应`);
      continue;
    }
    for (const [code, res] of errors) {
      const response = res.$ref ? resolveRef(res.$ref) : res;
      const schema = response.content?.['application/json']?.schema;
      if (schema?.$ref !== '#/components/schemas/ErrorResponse') {
        problems.push(`${method} ${path} ${code}: 错误体不是 ErrorResponse`);
      }
    }
  }
  assert.deepEqual(problems, []);
});

test('OpenAPI：反向验证——删除路由或枚举值必须被发现', () => {
  const expected = [...EXPECTED_OPERATIONS].sort();

  const droppedRoute = structuredClone(spec);
  delete droppedRoute.paths['/api/approvals'];
  assert.notDeepEqual(specRoutes(droppedRoute), expected, '删除契约路由未被发现');

  const droppedEnum = structuredClone(spec);
  droppedEnum.components.schemas.TaskState.enum.pop();
  assert.notDeepEqual(droppedEnum.components.schemas.TaskState.enum, Object.values(S), '删除状态枚举未被发现');
});

test('OpenAPI：状态与事件枚举跟实现保持一致', () => {
  assert.deepEqual(spec.components.schemas.TaskState.enum, Object.values(S));
  assert.deepEqual(spec.components.schemas.EventType.enum, EVENT_TYPES);
  assert.deepEqual(spec.components.schemas.ApproveRequest.properties.decision.enum, ['approve', 'reject']);
  assert.deepEqual(spec.components.schemas.Approval.properties.decision.enum, ['approve', 'reject']);
});

test('OpenAPI：路径参数均已声明', () => {
  for (const [path, item] of Object.entries(spec.paths)) {
    const names = [...path.matchAll(/\{([^}]+)\}/g)].map((m) => m[1]);
    for (const [method, op] of Object.entries(item)) {
      if (!['get', 'post', 'put', 'patch', 'delete'].includes(method)) continue;
      const params = [...(item.parameters ?? []), ...(op.parameters ?? [])].map((p) => (p.$ref ? resolveRef(p.$ref) : p));
      for (const name of names) {
        const hit = params.find((p) => p.in === 'path' && p.name === name);
        assert.ok(hit, `${method.toUpperCase()} ${path} 未声明路径参数 ${name}`);
        assert.equal(hit.required, true, `${path} 路径参数 ${name} 必须 required`);
      }
    }
  }
});

test('OpenAPI：示例符合对应 schema', () => {
  const errors = [];
  for (const { path, method, op } of operations) {
    for (const [media, body] of Object.entries(op.requestBody?.content ?? {})) {
      if (body.example !== undefined) validate(body.schema, body.example, `${method} ${path} request ${media}`, errors);
    }
    for (const [code, response] of Object.entries(op.responses)) {
      const res = response.$ref ? resolveRef(response.$ref) : response;
      for (const [media, body] of Object.entries(res.content ?? {})) {
        if (body.example !== undefined) validate(body.schema, body.example, `${method} ${path} ${code} ${media}`, errors);
      }
    }
  }
  assert.deepEqual(errors, []);
});

test('OpenAPI：TenderAnalysis schema 与归一化输出一致', () => {
  const task = { taskId: 'task_schema', agentProfile: 'bid-analysis' };
  const samples = [
    normalizeTenderAnalysis({
      status: 'succeeded',
      summary: '解析完成',
      overview: { projectName: '示例项目', locations: ['天津市', '北京市'] },
      qualifications: [
        {
          id: 'Q1',
          category: '资质',
          requirement: '具备独立法人资格',
          mandatory: '是',
          disqualifying: 1,
          confidence: '高可信',
          evidence: { section: '2.5.3.1', page: 1, quote: '任意一项不合格的投标文件，为无效投标' },
        },
      ],
      scoring: {
        method: '综合评分法',
        totalScore: '100 分',
        priceWeight: 30,
        items: [{ category: '技术标', item: '税源地', maxScore: '10分', criteria: '当地缴纳个税' }],
      },
      keyTerms: [{ term: '付款方式', value: '按季度结算' }],
      risks: [{ type: '废标', description: '资格审查不合格', consequence: '投标无效', confidence: 0.9 }],
      clarifications: [{ question: '是否可按季度结算', reason: '原文指向合同附件' }],
      clauses: [{ clause: '2.1', content: '旧版条款' }],
      promptVersion: 'bid-review/v2',
      generatedBy: { runtime: 'mock', model: '', template: 'tender-analysis/v1' },
      elapsedMs: 12,
    }, { task }),
    normalizeTenderAnalysis({ status: 'failed', errorCode: 'DSH_TURN_FAILED' }, { task }),
  ];

  for (const [i, sample] of samples.entries()) {
    const errors = [];
    validate(spec.components.schemas.TenderAnalysis, sample, `sample[${i}]`, errors);
    assert.deepEqual(errors, []);
  }
});
