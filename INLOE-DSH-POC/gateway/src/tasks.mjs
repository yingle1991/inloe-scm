/**
 * 任务存储与状态推进
 * 状态由 INLOE 管理，DSH 只上报运行事实（文档 4.4）。
 * 状态、审批、结果与事件由仓储在同一事务内落库；提交成功后再广播。
 */
import { randomUUID } from 'node:crypto';
import { S } from './stateMachine.mjs';
import { TaskEventBus } from './events.mjs';
import { GatewayError } from './errors.mjs';

export { GatewayError };

const DEFAULT_EVENT_FLUSH_TIMEOUT_MS = 1000;
const DEFAULT_EVENT_WRITE_TIMEOUT_MS = 10000;
const DEFAULT_EVENT_PUBLISH_TIMEOUT_MS = 5000;

function positiveInt(value, fallback) {
  const n = Number(value);
  return Number.isInteger(n) && n > 0 ? n : fallback;
}

export class TaskStore {
  constructor({
    bus = null,
    repository,
    now = () => new Date(),
    onTransition,
    eventFlushTimeoutMs = DEFAULT_EVENT_FLUSH_TIMEOUT_MS,
    eventWriteTimeoutMs = DEFAULT_EVENT_WRITE_TIMEOUT_MS,
    eventPublishTimeoutMs = DEFAULT_EVENT_PUBLISH_TIMEOUT_MS,
  } = {}) {
    if (!repository) throw new Error('TaskStore 需要 repository');
    this.bus = bus ?? new TaskEventBus({ repository });
    this.repository = repository;
    this.now = now;
    this.onTransition = onTransition;
    this.eventChains = new Map();
    this.eventFlushTimeoutMs = positiveInt(eventFlushTimeoutMs, DEFAULT_EVENT_FLUSH_TIMEOUT_MS);
    this.eventWriteTimeoutMs = positiveInt(eventWriteTimeoutMs, DEFAULT_EVENT_WRITE_TIMEOUT_MS);
    this.eventPublishTimeoutMs = positiveInt(eventPublishTimeoutMs, DEFAULT_EVENT_PUBLISH_TIMEOUT_MS);
  }

  async #publishAll(events) {
    for (const event of events ?? []) {
      try {
        await this.#withTimeout(
          this.bus.publish(event),
          this.eventPublishTimeoutMs,
          'GW_EVENT_PUBLISH_TIMEOUT',
          '事件广播超时',
        );
      } catch (err) {
        console.error('[gateway] event publish', err.code ?? err.message);
      }
    }
  }

  #withTimeout(promise, timeoutMs, code, message) {
    let timer = null;
    return Promise.race([
      Promise.resolve(promise),
      new Promise((_, reject) => {
        timer = setTimeout(() => {
          reject(Object.assign(new Error(message), { code }));
        }, timeoutMs);
        timer.unref?.();
      }),
    ]).finally(() => {
      if (timer) clearTimeout(timer);
    });
  }

  // 同一任务的即时事件串行落库并广播，调用方即使不 await 也能保持提交顺序；
  // 单条事件超时只影响该事件，不能让整个事件链和状态迁移永久挂起。
  emit(taskId, type, payload = {}) {
    const at = this.now().toISOString();
    const prev = this.eventChains.get(taskId) ?? Promise.resolve();
    const next = prev
      .catch(() => {})
      .then(async () => {
        const event = await this.#withTimeout(
          this.repository.appendEvent(taskId, { type, payload, at }),
          this.eventWriteTimeoutMs,
          'GW_EVENT_WRITE_TIMEOUT',
          `事件落库超时：${type}`,
        );
        try {
          await this.#withTimeout(
            this.bus.publish(event),
            this.eventPublishTimeoutMs,
            'GW_EVENT_PUBLISH_TIMEOUT',
            `事件广播超时：${type}`,
          );
        } catch (err) {
          console.error('[gateway] event publish', err.code ?? err.message);
        }
        return event;
      });
    this.eventChains.set(taskId, next);
    next
      .catch((err) => console.error('[gateway] appendEvent', err.code ?? err.message))
      .finally(() => {
        if (this.eventChains.get(taskId) === next) this.eventChains.delete(taskId);
      });
    return next;
  }

  async #flush(taskId, operation = 'state') {
    const pending = this.eventChains.get(taskId);
    if (!pending) return;
    let timer = null;
    try {
      await Promise.race([
        pending.catch(() => {}),
        new Promise((resolve) => {
          timer = setTimeout(() => {
            console.warn('[gateway] event flush timeout', taskId, operation);
            resolve();
          }, this.eventFlushTimeoutMs);
          timer.unref?.();
        }),
      ]);
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  async create(payload) {
    const { clientRequestId } = payload;
    const id = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
    const at = this.now().toISOString();
    const task = {
      taskId: id,
      tenantId: payload.tenantId,
      orgId: payload.orgId ?? null,
      projectId: payload.projectId,
      taskType: payload.taskType,
      agentProfile: payload.agentProfile,
      clientRequestId: clientRequestId ?? null,
      createdBy: payload.createdBy ?? null,
      state: S.CREATED,
      stateChangedAt: at,
      approvalRequired: Boolean(payload.context?.approvalRequired),
      toolAllowlist: payload.context?.toolAllowlist ?? [],
      knowledgeScope: payload.context?.knowledgeScope ?? 'project',
      modelProviderId: payload.context?.modelProviderId ?? null,
      modelName: payload.context?.model ?? null,
      deadlineAt: payload.context?.deadlineAt ?? null,
      timeoutAt: null,
      approvalTimeoutAt: null,
      toolCallCount: 0,
      input: payload.input ?? {},
      result: null,
      errorCode: null,
      sessionRef: null,
      ownerInstanceId: null,
      ownerHeartbeatAt: null,
      approvals: [],
      createdAt: at,
    };

    const { task: created, replayed, events } = await this.repository.createTask(task);
    if (!replayed) await this.#publishAll(events);
    return { task: created, replayed };
  }

  async get(taskId) {
    return this.repository.getTask(taskId);
  }

  async findByRequestId(tenantId, clientRequestId) {
    if (!clientRequestId) return null;
    return this.repository.findByRequestId(tenantId, clientRequestId);
  }

  async transition(taskId, to, patch = {}) {
    await this.#flush(taskId, 'transition');
    const { task, from, skipped, events } = await this.repository.transition(taskId, to, patch);
    if (skipped) return task;
    await this.#publishAll(events);
    await this.onTransition?.(task, from, to);
    return task;
  }

  async setResult(taskId, result) {
    await this.#flush(taskId, 'setResult');
    const { task, from, skipped, events } = await this.repository.setResult(taskId, result);
    // 终态保护：任务已被取消或判超时后，迟到结果不得再推进状态
    if (skipped) return task;
    await this.#publishAll(events);
    await this.onTransition?.(task, from, task.state);
    return task;
  }

  async setSessionRef(taskId, sessionRef) {
    return this.repository.setSessionRef(taskId, sessionRef);
  }

  async setTimeoutAt(taskId, timeoutAt) {
    return this.repository.setTimeoutAt(taskId, timeoutAt);
  }

  async setApprovalTimeoutAt(taskId, approvalTimeoutAt) {
    return this.repository.setApprovalTimeoutAt(taskId, approvalTimeoutAt);
  }

  async recordAudit(entry) {
    return this.repository.recordAudit(entry);
  }

  async incrementToolCall(taskId) {
    return this.repository.incrementToolCall(taskId);
  }

  async addApproval(taskId, approval) {
    await this.#flush(taskId, 'addApproval');
    const { approval: stored, events } = await this.repository.addApproval(taskId, approval);
    await this.#publishAll(events);
    return stored;
  }

  async resolveApproval(taskId, { approvalId, decision, reviewerId, reason }) {
    await this.#flush(taskId, 'resolveApproval');
    const { approval, replayed, events } = await this.repository.resolveApproval(taskId, {
      approvalId,
      decision,
      reviewerId,
      reason,
    });
    if (!replayed) await this.#publishAll(events);
    return { approval, replayed };
  }

  async list({ tenantId, projectId } = {}) {
    return this.repository.list({ tenantId, projectId });
  }

  async claimOwner(taskId, instanceId, { at, staleBefore } = {}) {
    return this.repository.claimTask(taskId, instanceId, { at, staleBefore });
  }

  async touchOwners(instanceId, at) {
    return this.repository.touchTaskOwners(instanceId, at);
  }

  async listUnfinished() {
    return this.repository.listUnfinished();
  }

  async countActive(tenantId) {
    return this.repository.countActive(tenantId);
  }

  async ping() {
    return this.repository.ping();
  }
}
