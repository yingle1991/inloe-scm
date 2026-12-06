/**
 * 思考过程采集：落定事件里的 reasoning 流只上报元信息，全文经 saveThinking 落任务目录。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { DshRuntime } from '../src/runtime/dsh.mjs';

const FIXTURE = path.join(import.meta.dirname, 'fixtures', 'fake-dsh.mjs');
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

function makeCtx(taskId) {
  const ctx = {
    task: {
      taskId,
      tenantId: 'tenant_001',
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      input: { fileIds: [] },
      timeoutAt: new Date(Date.now() + 60_000).toISOString(),
    },
    emitted: [],
    savedThinking: [],
    emit(type, payload) {
      ctx.emitted.push({ type, payload });
    },
    async saveThinking(record) {
      ctx.savedThinking.push(record);
    },
    async setResult() {},
  };
  return ctx;
}

test('reasoning 流生成 AGENT_THINKING 元信息事件，全文不进入事件体', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-thinking-'));
  process.env.FAKE_DSH_MODE = 'thinking';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
  });

  const ctx = makeCtx('task_thinking');
  await runtime.start(ctx);

  const saved = ctx.savedThinking.find((item) => item.source === 'message');
  assert.ok(saved, '应把思考全文交给 saveThinking');
  assert.equal(saved.turn, 1);
  assert.equal(saved.step, 1);
  assert.equal(saved.text, '先通读资格条件，再整理评分办法。');

  const event = ctx.emitted.find((item) => item.type === 'AGENT_THINKING');
  assert.ok(event, '应上报 AGENT_THINKING 事件');
  assert.equal(event.payload.chars, saved.text.length);
  assert.equal(event.payload.durationMs, 200);
  assert.equal(event.payload.turn, 1);
  assert.equal(event.payload.step, 1);
  assert.equal(event.payload.text, undefined, '事件体不得携带思考全文');
});
