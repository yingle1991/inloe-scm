/**
 * DSH 进程池：全局/租户并发上限、FIFO 排队、排队超时、取消与回收。
 *
 * 只负责槽位生命周期，不关心 JSON-RPC：
 *  - acquire() 拿到租约（可能排队），release() 归还；
 *  - attach() 绑定具体 DshProcess，取消时可直接终止该进程；
 *  - cancel() 对排队项立即拒绝，对运行项调用 process.abort()。
 */
export class DshProcessPool {
  constructor({
    maxProcesses = 8,
    maxProcessesPerTenant = 4,
    queueTimeoutMs = 30000,
    onError = null,
  } = {}) {
    this.maxProcesses = Math.max(1, Number(maxProcesses) || 8);
    this.maxProcessesPerTenant = Math.max(1, Number(maxProcessesPerTenant) || 4);
    this.queueTimeoutMs = Math.max(0, Number(queueTimeoutMs) || 0);
    this.onError = onError;
    this.active = new Map(); // taskId -> { tenantId, process, cancelRequested, reason }
    this.queue = []; // { taskId, tenantId, resolve, reject, timer }
    this.closed = false;
  }

  get stats() {
    const byTenant = {};
    for (const entry of this.active.values()) {
      byTenant[entry.tenantId] = (byTenant[entry.tenantId] ?? 0) + 1;
    }
    return { active: this.active.size, queued: this.queue.length, byTenant };
  }

  #tenantActive(tenantId, excludeTaskId = null) {
    let count = 0;
    for (const [taskId, entry] of this.active) {
      if (taskId !== excludeTaskId && entry.tenantId === tenantId) count += 1;
    }
    return count;
  }

  #hasCapacity(tenantId) {
    return (
      this.active.size < this.maxProcesses &&
      this.#tenantActive(tenantId) < this.maxProcessesPerTenant
    );
  }

  acquire({ taskId, tenantId = 'default', timeoutMs }) {
    if (this.closed) {
      return Promise.reject(Object.assign(new Error('DSH 进程池已关闭'), { code: 'GW_DSH_POOL_CLOSED' }));
    }
    if (this.active.has(taskId) || this.queue.some((q) => q.taskId === taskId)) {
      return Promise.reject(Object.assign(new Error(`任务 ${taskId} 已在进程池中`), { code: 'GW_DSH_DUPLICATE_TASK' }));
    }
    if (this.#hasCapacity(tenantId)) {
      this.active.set(taskId, { tenantId, process: null, cancelRequested: false, reason: null });
      return Promise.resolve(this.#leaseFor(taskId, tenantId));
    }

    const waitMs = timeoutMs == null ? this.queueTimeoutMs : Math.max(0, Number(timeoutMs));
    return new Promise((resolve, reject) => {
      const entry = { taskId, tenantId, resolve, reject, timer: null };
      entry.timer = setTimeout(() => {
        const idx = this.queue.indexOf(entry);
        if (idx < 0) return;
        this.queue.splice(idx, 1);
        reject(Object.assign(new Error(`DSH 进程排队超时（${waitMs}ms）`), { code: 'GW_DSH_QUEUE_TIMEOUT' }));
      }, waitMs);
      entry.timer.unref?.();
      this.queue.push(entry);
    });
  }

  #leaseFor(taskId, tenantId) {
    return {
      taskId,
      tenantId,
      released: false,
      release: () => this.release(taskId),
    };
  }

  /** 把已拉起的进程挂到租约上；若排队期间已被取消，立即中止 */
  attach(taskId, process) {
    const entry = this.active.get(taskId);
    if (!entry) return;
    entry.process = process;
    if (entry.cancelRequested) {
      Promise.resolve(process.abort(entry.reason ?? 'cancelled')).catch((err) => this.onError?.(err));
    }
  }

  release(taskId) {
    if (!this.active.has(taskId)) return;
    this.active.delete(taskId);
    this.#pump();
  }

  cancel(taskId, reason = 'cancelled') {
    const code = reason === 'timeout' ? 'GW_TASK_TIMEOUT' : 'GW_TASK_CANCELLED';
    const queuedIdx = this.queue.findIndex((q) => q.taskId === taskId);
    if (queuedIdx >= 0) {
      const [entry] = this.queue.splice(queuedIdx, 1);
      clearTimeout(entry.timer);
      entry.reject(Object.assign(new Error(`任务 ${taskId} 在排队中被取消`), { code }));
      return true;
    }
    const entry = this.active.get(taskId);
    if (!entry) return false;
    if (entry.process) {
      Promise.resolve(entry.process.abort(reason)).catch((err) => this.onError?.(err));
    } else {
      entry.cancelRequested = true;
      entry.reason = reason;
    }
    return true;
  }

  #pump() {
    if (this.closed) return;
    for (let i = 0; i < this.queue.length; ) {
      const entry = this.queue[i];
      if (!this.#hasCapacity(entry.tenantId)) {
        i += 1;
        continue;
      }
      this.queue.splice(i, 1);
      clearTimeout(entry.timer);
      this.active.set(entry.taskId, { tenantId: entry.tenantId, process: null, cancelRequested: false, reason: null });
      entry.resolve(this.#leaseFor(entry.taskId, entry.tenantId));
    }
  }

  close(reason = 'cancelled') {
    this.closed = true;
    for (const entry of this.queue.splice(0)) {
      clearTimeout(entry.timer);
      entry.reject(Object.assign(new Error('DSH 进程池已关闭'), { code: 'GW_DSH_POOL_CLOSED' }));
    }
    for (const entry of this.active.values()) {
      if (entry.process) Promise.resolve(entry.process.abort(reason)).catch((err) => this.onError?.(err));
    }
    this.active.clear();
  }
}

export default DshProcessPool;
