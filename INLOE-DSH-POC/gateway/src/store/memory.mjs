import { randomUUID } from 'node:crypto';
import { assertTransition, isTerminal } from '../stateMachine.mjs';
import { GatewayError } from '../errors.mjs';
import { eventIdFor } from '../events.mjs';

const clone = (value) => structuredClone(value);

export class MemoryTaskRepository {
  constructor({ now = () => new Date() } = {}) {
    this.now = now;
    this.tasks = new Map();
    this.requests = new Map();
    this.events = new Map();
    this.executions = new Map();
    this.audits = [];
  }

  #requestKey(tenantId, clientRequestId) {
    return `${tenantId}\u0000${clientRequestId}`;
  }

  #raw(taskId) {
    const task = this.tasks.get(taskId);
    if (!task) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
    return task;
  }

  #appendEvent(taskId, type, payload, at = this.now().toISOString()) {
    const list = this.events.get(taskId) ?? [];
    const seq = list.length + 1;
    const event = { eventId: eventIdFor(taskId, seq), taskId, seq, type, at, payload: clone(payload ?? {}) };
    list.push(event);
    this.events.set(taskId, list);
    return clone(event);
  }

  async createTask(task) {
    if (task.clientRequestId) {
      const existingId = this.requests.get(this.#requestKey(task.tenantId, task.clientRequestId));
      if (existingId) return { task: clone(this.tasks.get(existingId)), replayed: true, events: [] };
    }
    this.tasks.set(task.taskId, clone(task));
    if (task.clientRequestId) {
      this.requests.set(this.#requestKey(task.tenantId, task.clientRequestId), task.taskId);
    }
    const event = this.#appendEvent(task.taskId, 'TASK_STATE_CHANGED', { from: null, to: task.state }, task.stateChangedAt);
    return { task: clone(task), replayed: false, events: [event] };
  }

  async getTask(taskId) {
    return clone(this.#raw(taskId));
  }

  async findByRequestId(tenantId, clientRequestId) {
    if (!clientRequestId) return null;
    const id = this.requests.get(this.#requestKey(tenantId, clientRequestId));
    return id ? clone(this.tasks.get(id)) : null;
  }

  async transition(taskId, to, patch = {}) {
    const task = this.#raw(taskId);
    if (isTerminal(task.state) && task.state === to) {
      return { task: clone(task), from: task.state, skipped: true, events: [] };
    }
    assertTransition(task.state, to);
    const from = task.state;
    Object.assign(task, patch, { state: to, stateChangedAt: this.now().toISOString() });
    const event = this.#appendEvent(taskId, 'TASK_STATE_CHANGED', { from, to }, task.stateChangedAt);
    return { task: clone(task), from, skipped: false, events: [event] };
  }

  async setResult(taskId, result) {
    const task = this.#raw(taskId);
    if (isTerminal(task.state)) return { task: clone(task), from: task.state, skipped: true, events: [] };
    const from = task.state;
    const failed = result?.status === 'failed';
    task.result = clone(result);
    task.state = failed ? 'FAILED' : 'COMPLETED';
    task.errorCode = failed ? (result.errorCode ?? 'AGENT_RESULT_FAILED') : null;
    task.stateChangedAt = this.now().toISOString();
    const events = [
      this.#appendEvent(taskId, 'TASK_STATE_CHANGED', { from, to: task.state }, task.stateChangedAt),
      this.#appendEvent(taskId, 'RESULT_READY', result, task.stateChangedAt),
    ];
    return { task: clone(task), from, skipped: false, events };
  }

  async setSessionRef(taskId, sessionRef) {
    const task = this.#raw(taskId);
    task.sessionRef = sessionRef;
    return clone(task);
  }

  async setTimeoutAt(taskId, timeoutAt) {
    const task = this.#raw(taskId);
    task.timeoutAt = timeoutAt;
    return clone(task);
  }

  async setApprovalTimeoutAt(taskId, approvalTimeoutAt) {
    const task = this.#raw(taskId);
    task.approvalTimeoutAt = approvalTimeoutAt;
    return clone(task);
  }

  async recordAudit({ tenantId, actor, actorType, action, object, detail } = {}) {
    const audit = {
      auditId: `aud_${randomUUID().replace(/-/g, '').slice(0, 22)}`,
      tenantId,
      actor,
      actorType,
      action,
      object,
      detail: clone(detail ?? {}),
      at: this.now().toISOString(),
    };
    this.audits.push(audit);
    return clone(audit);
  }

  async incrementToolCall(taskId) {
    const task = this.#raw(taskId);
    task.toolCallCount += 1;
    return task.toolCallCount;
  }

  async addApproval(taskId, approval) {
    const task = this.#raw(taskId);
    if (isTerminal(task.state)) {
      throw new GatewayError('GW_TASK_TERMINAL', 409, `任务已进入终态 ${task.state}，拒绝新的审批请求`);
    }
    const stored = clone(approval);
    task.approvals.push(stored);
    const event = this.#appendEvent(taskId, 'APPROVAL_REQUIRED', stored, approval.requestedAt);
    return { approval: clone(stored), events: [event] };
  }

  async resolveApproval(taskId, { approvalId, decision, reviewerId, reason }) {
    const task = this.#raw(taskId);
    const approval = task.approvals.find((a) => a.approvalId === approvalId);
    if (!approval) throw new GatewayError('GW_APPROVAL_NOT_FOUND', 404, `审批不存在：${approvalId}`);
    if (approval.resolved) return { approval: clone(approval), replayed: true, events: [] };
    if (isTerminal(task.state)) {
      throw new GatewayError('GW_TASK_TERMINAL', 409, `任务已进入终态 ${task.state}，拒绝迟到的审批`);
    }
    approval.resolved = true;
    approval.decision = decision;
    approval.reviewerId = reviewerId ?? 'unknown';
    approval.reason = reason ?? '';
    approval.resolvedAt = this.now().toISOString();
    const event = this.#appendEvent(taskId, 'APPROVAL_RESOLVED', {
      approvalId,
      decision,
      reviewerId: approval.reviewerId,
      reason: approval.reason,
    });
    return { approval: clone(approval), replayed: false, events: [event] };
  }

  async appendEvent(taskId, { type, payload = {}, at } = {}) {
    this.#raw(taskId);
    return this.#appendEvent(taskId, type, payload, at);
  }

  async listEvents(taskId, { afterSeq = 0, limit } = {}) {
    const list = this.events.get(taskId) ?? [];
    let out = list.filter((e) => e.seq > afterSeq);
    if (limit && out.length > limit) out = out.slice(0, limit);
    return out.map(clone);
  }

  async lastEventSeq(taskId) {
    return (this.events.get(taskId) ?? []).length;
  }

  async getEvent(taskId, eventId) {
    const event = (this.events.get(taskId) ?? []).find((e) => e.eventId === eventId);
    return event ? clone(event) : null;
  }

  async list({ tenantId, projectId } = {}) {
    return [...this.tasks.values()]
      .filter((t) => (!tenantId || t.tenantId === tenantId) && (!projectId || t.projectId === projectId))
      .map(clone);
  }

  async listApprovals({
    tenantId,
    projectId = null,
    taskId = null,
    status = 'PENDING',
    excludeCreator = null,
    requestedAfter = null,
    after = null,
    limit = 20,
  } = {}) {
    const items = [];
    for (const task of this.tasks.values()) {
      if (task.tenantId !== tenantId) continue;
      if (projectId && task.projectId !== projectId) continue;
      if (taskId && task.taskId !== taskId) continue;
      if (excludeCreator && task.createdBy === excludeCreator) continue;
      for (const approval of task.approvals ?? []) {
        const state = !approval.resolved ? 'PENDING' : approval.decision === 'approve' ? 'APPROVED' : 'REJECTED';
        if (state !== status) continue;
        items.push({
          approvalId: approval.approvalId,
          taskId: task.taskId,
          projectId: task.projectId,
          taskType: task.taskType,
          taskState: task.state,
          tool: approval.tool,
          level: approval.level,
          reason: approval.reason ?? null,
          requestedAt: approval.requestedAt,
          createdBy: task.createdBy ?? null,
        });
      }
    }
    items.sort((a, b) => (a.requestedAt === b.requestedAt
      ? a.approvalId.localeCompare(b.approvalId)
      : a.requestedAt.localeCompare(b.requestedAt)));
    const filtered = after
      ? items.filter((i) =>
          i.requestedAt > after.requestedAt
          || (i.requestedAt === after.requestedAt && i.approvalId > after.approvalId))
      : items;
    const bounded = requestedAfter
      ? filtered.filter((i) => i.requestedAt > requestedAfter)
      : filtered;
    const page = bounded.slice(0, limit);
    return { items: page.map(clone), hasMore: bounded.length > limit };
  }

  async listUnfinished() {
    const ACTIVE = ['AUTHORIZED', 'QUEUED', 'RUNNING', 'WAITING_APPROVAL'];
    return [...this.tasks.values()].filter((t) => ACTIVE.includes(t.state)).map(clone);
  }

  async countActive(tenantId) {
    let count = 0;
    for (const t of this.tasks.values()) {
      if (t.tenantId === tenantId && !isTerminal(t.state)) count += 1;
    }
    return count;
  }

  async claimTask(taskId, instanceId, { at = this.now().toISOString(), staleBefore = null } = {}) {
    const task = this.#raw(taskId);
    if (isTerminal(task.state)) return false;
    const owned = task.ownerInstanceId;
    const heartbeat = task.ownerHeartbeatAt ? Date.parse(task.ownerHeartbeatAt) : NaN;
    const stale = !owned || !Number.isFinite(heartbeat) || (staleBefore != null && heartbeat < Date.parse(staleBefore));
    if (!stale && owned !== instanceId) return false;
    task.ownerInstanceId = instanceId;
    task.ownerHeartbeatAt = at;
    return true;
  }

  async touchTaskOwners(instanceId, at = this.now().toISOString()) {
    let touched = 0;
    for (const task of this.tasks.values()) {
      if (task.ownerInstanceId !== instanceId || isTerminal(task.state)) continue;
      task.ownerHeartbeatAt = at;
      touched += 1;
    }
    return touched;
  }

  async ping() {
    return true;
  }

  async startExecution(execution) {
    this.executions.set(execution.executionId, clone(execution));
    return clone(execution);
  }

  async finishExecution(executionId, patch = {}) {
    const execution = this.executions.get(executionId);
    if (!execution) return null;
    Object.assign(execution, patch);
    return clone(execution);
  }

  async markCancelRequested(executionId, at = this.now().toISOString()) {
    const execution = this.executions.get(executionId);
    if (!execution) return null;
    if (!execution.cancelRequestedAt) execution.cancelRequestedAt = at;
    return clone(execution);
  }

  async markProcessExited(executionId, { at = this.now().toISOString(), exitCode = null } = {}) {
    const execution = this.executions.get(executionId);
    if (!execution) return null;
    execution.processExitedAt = execution.processExitedAt ?? at;
    if (exitCode != null) execution.exitCode = exitCode;
    return clone(execution);
  }

  async getExecution(executionId) {
    const execution = this.executions.get(executionId);
    return execution ? clone(execution) : null;
  }

  async closeOpenExecutions(at = this.now().toISOString(), { taskIds = null } = {}) {
    let closed = 0;
    const filter = taskIds ? new Set(taskIds) : null;
    for (const execution of this.executions.values()) {
      if (execution.endedAt) continue;
      if (filter && !filter.has(execution.taskId)) continue;
      Object.assign(execution, { endedAt: at, exitCode: -1, processExitedAt: at });
      closed += 1;
    }
    return closed;
  }

  async close() {}
}

export default MemoryTaskRepository;
