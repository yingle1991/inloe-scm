/**
 * 任务存储与状态推进
 * 状态由 INLOE 管理，DSH 只上报运行事实（文档 4.4）。
 */
import { randomUUID } from 'node:crypto';
import { S, assertTransition, isTerminal } from './stateMachine.mjs';
import { TaskEventBus } from './events.mjs';

export class GatewayError extends Error {
  constructor(code, status, message) {
    super(message ?? code);
    this.code = code;
    this.status = status;
  }
}

export class TaskStore {
  constructor({ bus = new TaskEventBus(), now = () => new Date(), onTransition } = {}) {
    this.bus = bus;
    this.now = now;
    this.onTransition = onTransition;
    this.tasks = new Map();
    this.byRequestId = new Map();
  }

  create(payload) {
    const { clientRequestId } = payload;
    if (clientRequestId && this.byRequestId.has(clientRequestId)) {
      return { task: this.tasks.get(this.byRequestId.get(clientRequestId)), replayed: true };
    }

    const id = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
    const task = {
      taskId: id,
      tenantId: payload.tenantId,
      projectId: payload.projectId,
      taskType: payload.taskType,
      agentProfile: payload.agentProfile,
      state: S.CREATED,
      stateChangedAt: this.now().toISOString(),
      approvalRequired: Boolean(payload.context?.approvalRequired),
      toolAllowlist: payload.context?.toolAllowlist ?? [],
      knowledgeScope: payload.context?.knowledgeScope ?? 'project',
      deadlineAt: payload.context?.deadlineAt ?? null,
      timeoutAt: null,
      toolCallCount: 0,
      input: payload.input ?? {},
      result: null,
      errorCode: null,
      sessionRef: null,
      approvals: [],
      createdAt: this.now().toISOString(),
    };

    this.tasks.set(id, task);
    if (clientRequestId) this.byRequestId.set(clientRequestId, id);
    this.bus.emit(id, 'TASK_STATE_CHANGED', { from: null, to: S.CREATED });
    return { task, replayed: false };
  }

  get(taskId) {
    const t = this.tasks.get(taskId);
    if (!t) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
    return t;
  }

  transition(taskId, to, patch = {}) {
    const task = this.get(taskId);
    if (isTerminal(task.state) && task.state === to) return task;
    assertTransition(task.state, to);
    const from = task.state;
    Object.assign(task, patch, { state: to, stateChangedAt: this.now().toISOString() });
    this.bus.emit(taskId, 'TASK_STATE_CHANGED', { from, to });
    this.onTransition?.(task, from, to);
    return task;
  }

  setResult(taskId, result) {
    const task = this.get(taskId);
    // 终态保护：任务已被取消或判超时后，迟到结果不得再推进状态（否则触发非法迁移）
    if (isTerminal(task.state)) return task;
    task.result = result;
    const failed = result?.status === 'failed';
    this.transition(taskId, failed ? S.FAILED : S.COMPLETED, {
      errorCode: failed ? (result.errorCode ?? 'AGENT_RESULT_FAILED') : null,
    });
    this.bus.emit(taskId, 'RESULT_READY', result);
    return task;
  }

  setSessionRef(taskId, sessionRef) {
    const task = this.get(taskId);
    task.sessionRef = sessionRef;
    return task;
  }

  addApproval(taskId, approval) {
    const task = this.get(taskId);
    task.approvals.push(approval);
    this.bus.emit(taskId, 'APPROVAL_REQUIRED', approval);
    return approval;
  }

  resolveApproval(taskId, { approvalId, decision, reviewerId, reason }) {
    const task = this.get(taskId);
    const approval = task.approvals.find((a) => a.approvalId === approvalId);
    if (!approval) throw new GatewayError('GW_APPROVAL_NOT_FOUND', 404, `审批不存在：${approvalId}`);
    if (approval.resolved) return approval;
    approval.resolved = true;
    approval.decision = decision;
    approval.reviewerId = reviewerId ?? 'unknown';
    approval.reason = reason ?? '';
    approval.resolvedAt = this.now().toISOString();
    this.bus.emit(taskId, 'APPROVAL_RESOLVED', {
      approvalId,
      decision,
      reviewerId: approval.reviewerId,
      reason: approval.reason,
    });
    return approval;
  }

  list({ tenantId, projectId } = {}) {
    return [...this.tasks.values()].filter(
      (t) => (!tenantId || t.tenantId === tenantId) && (!projectId || t.projectId === projectId),
    );
  }
}