/**
 * OpenAPI 契约漂移测试
 * 目的：接口/状态/事件变动时，docs/openapi.json 必须同步，否则测试失败。
 * 零依赖：自实现 $ref 解析与最小 JSON Schema 校验（只覆盖契约用到的关键字）。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { S } from '../src/stateMachine.mjs';

const SPEC_URL = new URL('../../docs/openapi.json', import.meta.url);

// 与 server.mjs / TaskController 的路由表一一对应；新增路由时同步维护
const EXPECTED_OPERATIONS = [
  'get /healthz',
  'get /readyz',
  'post /internal/files',
  'post /internal/agent/tasks',
  'get /internal/agent/tasks/{taskId}',
  'post /internal/agent/tasks/{taskId}/cancel',
  'post /internal/agent/tasks/{taskId}/approve',
  'get /internal/agent/tasks/{taskId}/events',
  'get /internal/agent/sessions/{sessionId}',
  'get /internal/agent/approvals',
  'get /api/auth/me',
  'get /api/auth/csrf',
  'get /api/tasks',
  'post /api/tasks',
  'get /api/tasks/{taskId}',
  'post /api/tasks/{taskId}/approve',
  'post /api/tasks/{taskId}/cancel',
  'get /api/audit',
  'get /api/approvals',
  'post /api/files/presign',
  'post /api/files/{fileId}/complete',
  'get /api/files/{fileId}',
];

const EVENT_TYPES = [
  'TASK_STATE_CHANGED',
  'AGENT_STEP_STARTED',
  'AGENT_STEP_ENDED',
  'TOOL_CALL_STARTED',
  'TOOL_CALL_ENDED',
  'APPROVAL_REQUIRED',
  'APPROVAL_RESOLVED',
  'RESULT_READY',
  'ERROR_RAISED',
];

const spec = JSON.parse(await readFile(SPEC_URL, 'utf8'));
const operations = [];
for (const [path, item] of Object.entries(spec.paths)) {
  for (const [method, op] of Object.entries(item)) {
    if (['get', 'post', 'put', 'patch', 'delete'].includes(method)) operations.push({ path, method, op });
  }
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
  const actual = operations.map(({ path, method }) => `${method} ${path}`).sort();
  const expected = [...EXPECTED_OPERATIONS].sort();
  assert.deepEqual(actual, expected);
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
