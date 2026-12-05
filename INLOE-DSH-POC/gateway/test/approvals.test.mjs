/**
 * W3-G1 审批待办：查询参数与内存仓储过滤/游标语义。
 * MySQL SQL 路径见 persistence.test.mjs 的门控用例。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { parseApprovalQuery } from '../src/approvals.mjs';

const TENANT = 'tenant_001';

function params(over = {}) {
  return new URLSearchParams({ tenantId: TENANT, ...over });
}

function baseTask(id, projectId, createdBy) {
  return {
    taskId: id,
    tenantId: TENANT,
    projectId,
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: null,
    createdBy,
    state: 'CREATED',
    stateChangedAt: '2026-12-05T00:00:00.000Z',
    approvalRequired: true,
    toolAllowlist: [],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: null,
    toolCallCount: 0,
    input: {},
    result: null,
    errorCode: null,
    sessionRef: null,
    approvals: [],
    createdAt: '2026-12-05T00:00:00.000Z',
  };
}

async function seed() {
  const repo = new MemoryTaskRepository();
  await repo.createTask(baseTask('task_alice', 'project_001', 'alice'));
  await repo.createTask(baseTask('task_bob', 'project_001', 'bob'));
  await repo.createTask(baseTask('task_carol', 'project_002', 'carol'));
  await repo.addApproval('task_alice', {
    approvalId: 'apr_1',
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库',
    requestedAt: '2026-12-05T01:00:00.000Z',
    resolved: false,
  });
  await repo.addApproval('task_bob', {
    approvalId: 'apr_2',
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库',
    requestedAt: '2026-12-05T01:00:00.000Z',
    resolved: false,
  });
  await repo.addApproval('task_carol', {
    approvalId: 'apr_3',
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库',
    requestedAt: '2026-12-05T01:00:01.000Z',
    resolved: false,
  });
  return repo;
}

test('审批游标：同一时间按 approvalId 稳定翻页，无重复无遗漏', async () => {
  const repo = await seed();
  const first = await repo.listApprovals({ tenantId: TENANT, projectId: 'project_001', limit: 1 });
  assert.equal(first.items.length, 1);
  assert.equal(first.hasMore, true);
  assert.equal(first.items[0].approvalId, 'apr_1');

  const second = await repo.listApprovals({
    tenantId: TENANT,
    projectId: 'project_001',
    limit: 1,
    after: { requestedAt: first.items[0].requestedAt, approvalId: first.items[0].approvalId },
  });
  assert.deepEqual(second.items.map((i) => i.approvalId), ['apr_2']);
  assert.equal(second.hasMore, false);
});

test('审批过滤：租户/项目/状态/排除创建人同时生效', async () => {
  const repo = await seed();

  const pending = await repo.listApprovals({
    tenantId: TENANT,
    projectId: 'project_001',
    excludeCreator: 'bob',
  });
  assert.deepEqual(pending.items.map((i) => i.approvalId), ['apr_1']);

  const otherTenant = await repo.listApprovals({ tenantId: 'tenant_002' });
  assert.equal(otherTenant.items.length, 0);

  const projectB = await repo.listApprovals({ tenantId: TENANT, projectId: 'project_002' });
  assert.deepEqual(projectB.items.map((i) => i.approvalId), ['apr_3']);

  await repo.resolveApproval('task_bob', {
    approvalId: 'apr_2',
    decision: 'approve',
    reviewerId: 'approver_bob',
    reason: 'ok',
  });
  const approved = await repo.listApprovals({
    tenantId: TENANT,
    projectId: 'project_001',
    status: 'APPROVED',
  });
  assert.deepEqual(approved.items.map((i) => i.approvalId), ['apr_2']);
  const pendingAfter = await repo.listApprovals({ tenantId: TENANT, projectId: 'project_001' });
  assert.deepEqual(pendingAfter.items.map((i) => i.approvalId), ['apr_1']);

  const requestedAfter = await repo.listApprovals({
    tenantId: TENANT,
    requestedAfter: '2026-12-05T01:00:00.000Z',
  });
  assert.deepEqual(requestedAfter.items.map((i) => i.approvalId), ['apr_3']);

  const byTask = await repo.listApprovals({ tenantId: TENANT, taskId: 'task_carol' });
  assert.deepEqual(byTask.items.map((i) => i.approvalId), ['apr_3']);
  assert.equal(byTask.items[0].taskId, 'task_carol');
});

test('审批参数：租户必填、limit 1-100、状态与游标校验', () => {
  assert.throws(() => parseApprovalQuery(new URLSearchParams()), (e) => e.code === 'GW_BAD_REQUEST');
  assert.throws(
    () => parseApprovalQuery(params({ limit: '0' })),
    (e) => e.code === 'GW_BAD_REQUEST',
  );
  assert.throws(
    () => parseApprovalQuery(params({ limit: '101' })),
    (e) => e.code === 'GW_BAD_REQUEST',
  );
  assert.throws(
    () => parseApprovalQuery(params({ status: 'DONE' })),
    (e) => e.code === 'GW_BAD_REQUEST',
  );
  assert.throws(
    () => parseApprovalQuery(params({ cursor: 'bad cursor' })),
    (e) => e.code === 'GW_BAD_REQUEST',
  );
  assert.throws(
    () => parseApprovalQuery(params({ requestedAfter: 'not-a-time' })),
    (e) => e.code === 'GW_BAD_REQUEST',
  );
  assert.throws(
    () => parseApprovalQuery(params({ taskId: 'bad task' })),
    (e) => e.code === 'GW_BAD_REQUEST',
  );

  const byTask = parseApprovalQuery(params({ taskId: 'task_alice' }));
  assert.equal(byTask.taskId, 'task_alice');

  const ok = parseApprovalQuery(params({ status: 'pending', cursor: '2026-12-05T01:00:00.000Z|apr_1' }));
  assert.equal(ok.status, 'PENDING');
  assert.equal(ok.after.approvalId, 'apr_1');
  assert.equal(ok.limit, 20);

  const bounded = parseApprovalQuery(params({ requestedAfter: '2026-12-05T09:00:00+08:00' }));
  assert.equal(bounded.requestedAfter, '2026-12-05T01:00:00.000Z');
});
