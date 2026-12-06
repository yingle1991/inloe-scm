import test from 'node:test';
import assert from 'node:assert/strict';
import { GatewayMetrics, extractTokenUsage } from '../src/metrics.mjs';

test('extractTokenUsage 兼容 DSH camelCase 与网关 snake_case', () => {
  assert.deepEqual(extractTokenUsage({ usage: { inputTokens: 10, outputTokens: 4, cacheReadTokens: 3 } }), {
    input: 10,
    output: 4,
    cache_read: 3,
    cache_write: 0,
    reasoning: 0,
  });
  assert.deepEqual(extractTokenUsage({ usage: { prompt_tokens: 7, completion_tokens: 2 } })?.output, 2);
  assert.equal(extractTokenUsage({ usage: { inputTokens: 0, outputTokens: 0 } }), null);
  assert.equal(extractTokenUsage({ message: 'no usage' }), null);
  assert.equal(extractTokenUsage(null), null);
});

test('GatewayMetrics 任务终态只计一次，直方图分桶正确', () => {
  const metrics = new GatewayMetrics();
  const task = {
    taskId: 'task_demo',
    createdAt: '2026-12-06T10:00:00.000Z',
    stateChangedAt: '2026-12-06T10:00:20.000Z',
    errorCode: null,
  };
  metrics.recordTaskTerminal(task, 'COMPLETED');
  metrics.recordTaskTerminal(task, 'COMPLETED');
  metrics.recordQueueWait(0.2);
  metrics.recordApproval({ decision: 'approve', mode: 'manual', waitSeconds: 42 });
  metrics.recordRetry('model-transient');
  metrics.recordSalvage(3);
  metrics.recordUsage({ input: 100, output: 20 });
  metrics.recordError('GW_TASK_TIMEOUT');

  const text = metrics.render({ approvalsPending: 2, instance: { runtime: 'dsh', state_store: 'mysql', replica: 'a"b' } }).join('\n');
  assert.match(text, /^gw_task_total\{outcome="completed"\} 1$/m);
  assert.match(text, /^gw_task_duration_seconds_bucket\{outcome="completed",le="30"\} 1$/m);
  assert.match(text, /^gw_task_duration_seconds_bucket\{outcome="completed",le="15"\} 0$/m);
  assert.match(text, /^gw_task_duration_seconds_count\{outcome="completed"\} 1$/m);
  assert.match(text, /^gw_task_queue_seconds_bucket\{le="0.5"\} 1$/m);
  assert.match(text, /^gw_approval_total\{decision="approve",mode="manual"\} 1$/m);
  assert.match(text, /^gw_approval_wait_seconds_sum\{mode="manual"\} 42$/m);
  assert.match(text, /^gw_turn_retries_total\{reason="model-transient"\} 1$/m);
  assert.match(text, /^gw_result_salvage_total 1$/m);
  assert.match(text, /^gw_result_salvage_repairs_total 3$/m);
  assert.match(text, /^gw_model_tokens_total\{kind="input"\} 100$/m);
  assert.match(text, /^gw_model_tokens_total\{kind="output"\} 20$/m);
  assert.match(text, /^gw_errors_total\{code="GW_TASK_TIMEOUT"\} 1$/m);
  assert.match(text, /^gw_approvals_pending 2$/m);
  assert.match(text, /^gw_instance_info\{runtime="dsh",state_store="mysql",replica="a\\"b"\} 1$/m);
});

test('GatewayMetrics 失败任务带 errorCode 自动计入错误计数', () => {
  const metrics = new GatewayMetrics();
  metrics.recordTaskTerminal(
    { taskId: 't1', createdAt: '2026-12-06T10:00:00.000Z', stateChangedAt: '2026-12-06T10:00:05.000Z', errorCode: 'GW_UPSTREAM_ERROR' },
    'FAILED',
  );
  const text = metrics.render().join('\n');
  assert.match(text, /^gw_task_total\{outcome="failed"\} 1$/m);
  assert.match(text, /^gw_errors_total\{code="GW_UPSTREAM_ERROR"\} 1$/m);
  assert.match(text, /^gw_task_duration_seconds_sum\{outcome="failed"\} 5$/m);
});
