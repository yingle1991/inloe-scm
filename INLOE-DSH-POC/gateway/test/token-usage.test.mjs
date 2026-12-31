import test from 'node:test';
import assert from 'node:assert/strict';
import { TokenUsageReporter, taskUsageEntry } from '../src/tokenUsage.mjs';

const task = {
  taskId: 'task_1',
  tenantId: 'tenant_001',
  projectId: 'project_001',
  orgId: 'org_1',
  createdBy: 'usr_1',
  agentProfile: 'bbmg-procurement',
  context: { modelProviderId: 'a100', model: 'deepseek-v4' },
};

test('taskUsageEntry 组装网关任务用量并优先使用事件元数据', () => {
  const entry = taskUsageEntry(
    task,
    { input: 1200, output: 300, cache_read: 400, cache_write: 50, reasoning: 80 },
    { provider: 'ali_a100', model: 'qwen3-max', sessionId: 'sess_1', turn: 2, step: 1, messageId: 'msg_9' },
    '2026-12-30T10:00:00.000Z',
  );

  assert.equal(entry.source, 'gateway_task');
  assert.equal(entry.tenantId, 'tenant_001');
  assert.equal(entry.userId, 'usr_1');
  assert.equal(entry.orgId, 'org_1');
  assert.equal(entry.projectId, 'project_001');
  assert.equal(entry.taskId, 'task_1');
  assert.equal(entry.sessionId, 'sess_1');
  assert.equal(entry.agentProfile, 'bbmg-procurement');
  assert.equal(entry.providerId, 'ali_a100');
  assert.equal(entry.model, 'qwen3-max');
  assert.equal(entry.inputTokens, 1200);
  assert.equal(entry.outputTokens, 300);
  assert.equal(entry.cacheReadTokens, 400);
  assert.equal(entry.cacheWriteTokens, 50);
  assert.equal(entry.reasoningTokens, 80);
  assert.equal(entry.eventKey, 'task_1:sess_1:t2s1:msg_9');
  assert.equal(entry.occurredAt, '2026-12-30T10:00:00.000Z');
});

test('taskUsageEntry 无 token、无租户或超长字段时安全处理', () => {
  assert.equal(taskUsageEntry(null, { input: 1 }), null);
  assert.equal(taskUsageEntry({ tenantId: 't' }, { input: 0, output: 0 }), null);
  assert.equal(taskUsageEntry({ tenantId: '' }, { input: 1 }), null);

  const entry = taskUsageEntry(
    { tenantId: 'tenant_001', taskId: 'x'.repeat(80), context: { model: 'm'.repeat(200) } },
    { input: 10, output: 5 },
  );
  assert.equal(entry.taskId.length, 64);
  assert.equal(entry.model.length, 128);
  assert.equal(entry.providerId, 'custom');
  assert.equal(entry.sessionId, `sess_${'x'.repeat(64)}`);
  assert.ok(entry.eventKey.length <= 512);
});

test('TokenUsageReporter 批量上报并携带内部令牌', async () => {
  const calls = [];
  const reporter = new TokenUsageReporter({
    baseUrl: 'http://api:8080/',
    secret: 'internal-secret',
    batchSize: 2,
    flushIntervalMs: 60000,
    fetchImpl: async (url, init) => {
      calls.push({ url, init });
      return { ok: true, status: 200, text: async () => '' };
    },
    logger: { warn() {}, error() {} },
  });

  assert.equal(reporter.record({ eventKey: 'a' }), true);
  assert.equal(reporter.record({ eventKey: 'b' }), true);
  assert.equal(reporter.record({ eventKey: 'c' }), true);
  const result = await reporter.flush();

  assert.equal(result.sent, 3);
  assert.equal(calls.length, 2);
  assert.equal(calls[0].url, 'http://api:8080/internal/token-usage/ingest');
  assert.equal(calls[0].init.method, 'POST');
  assert.equal(calls[0].init.headers['X-Internal-Token'], 'internal-secret');
  assert.deepEqual(JSON.parse(calls[0].init.body), { items: [{ eventKey: 'a' }, { eventKey: 'b' }] });
  assert.deepEqual(JSON.parse(calls[1].init.body), { items: [{ eventKey: 'c' }] });
  assert.equal(reporter.queue.length, 0);
});

test('TokenUsageReporter 未配置凭据时禁用且不入队', () => {
  const reporter = new TokenUsageReporter({ baseUrl: 'http://api:8080', secret: '' });
  assert.equal(reporter.enabled, false);
  assert.equal(reporter.record({ eventKey: 'a' }), false);
  assert.equal(reporter.queue.length, 0);
});

test('TokenUsageReporter 服务端异常保留队列并在下次重试', async () => {
  let attempt = 0;
  const warnings = [];
  const reporter = new TokenUsageReporter({
    baseUrl: 'http://api:8080',
    secret: 's',
    batchSize: 10,
    flushIntervalMs: 60000,
    retryBaseMs: 60000,
    fetchImpl: async () => {
      attempt += 1;
      if (attempt === 1) return { ok: false, status: 503, text: async () => 'busy' };
      return { ok: true, status: 200, text: async () => '' };
    },
    logger: { warn: (msg) => warnings.push(msg), error() {} },
  });

  reporter.record({ eventKey: 'a' });
  const first = await reporter.flush();
  assert.equal(first.sent, 0);
  assert.equal(reporter.queue.length, 1);
  assert.equal(warnings.length, 1);
  assert.match(warnings[0], /503/);

  const second = await reporter.flush();
  assert.equal(second.sent, 1);
  assert.equal(reporter.queue.length, 0);
  assert.equal(attempt, 2);
});

test('TokenUsageReporter 业务校验 4xx 丢弃整批不重试', async () => {
  const errors = [];
  let calls = 0;
  const reporter = new TokenUsageReporter({
    baseUrl: 'http://api:8080',
    secret: 's',
    batchSize: 10,
    flushIntervalMs: 60000,
    fetchImpl: async () => {
      calls += 1;
      return { ok: false, status: 400, text: async () => '{"error":{"code":"TOKEN_USAGE_INVALID"}}' };
    },
    logger: { warn() {}, error: (msg) => errors.push(msg) },
  });

  reporter.record({ eventKey: 'bad' });
  const result = await reporter.flush();

  assert.equal(result.dropped, 1);
  assert.equal(reporter.queue.length, 0);
  assert.equal(calls, 1);
  assert.match(errors[0], /TOKEN_USAGE_INVALID/);
});

test('TokenUsageReporter 队列达到上限时丢弃最旧记录', async () => {
  const reporter = new TokenUsageReporter({
    baseUrl: 'http://api:8080',
    secret: 's',
    batchSize: 2,
    maxQueue: 3,
    flushIntervalMs: 60000,
    fetchImpl: async () => ({ ok: true, status: 200, text: async () => '' }),
    logger: { warn() {}, error() {} },
  });

  for (let i = 0; i < 5; i += 1) reporter.record({ eventKey: String(i) });
  assert.equal(reporter.queue.length, 3);
  assert.equal(reporter.dropped, 2);
  assert.equal(reporter.queue[0].eventKey, '2');
});
