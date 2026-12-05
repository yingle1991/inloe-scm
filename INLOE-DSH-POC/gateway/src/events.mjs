/**
 * 任务事件总线
 * 契约（对应文档 4.5）：seq 单调递增且连续、支持 Last-Event-ID 续传、事件体不含思维链。
 *
 * A3 起事件事实源在仓储（gw_task_event）；本类只负责：
 *  - 订阅时从仓储回放 seq > lastSeq 的事件；
 *  - 收到本地提交或跨副本通知后，按游标从仓储补拉并推送，天然去重、不丢空洞；
 *  - 通过 broadcaster（Redis Pub/Sub）把 eventId 通知给其他副本。
 */
const REPLAY_BATCH = 200;

export function eventIdFor(taskId, seq) {
  return `evt_${taskId}_${String(seq).padStart(6, '0')}`;
}

export function parseSeq(lastEventId) {
  if (!lastEventId) return 0;
  const m = String(lastEventId).match(/(\d+)$/);
  return m ? Number(m[1]) : 0;
}

export function assertSeqContinuous(events) {
  for (let i = 1; i < events.length; i += 1) {
    if (events[i].seq !== events[i - 1].seq + 1) {
      const err = new Error(`事件 seq 断链：${events[i - 1].seq} -> ${events[i].seq}`);
      err.code = 'EVENT_SEQ_GAP';
      throw err;
    }
  }
  return true;
}

export class TaskEventBus {
  constructor({ repository, broadcaster = null, instanceId = 'local', onError = null } = {}) {
    if (!repository) throw new Error('TaskEventBus 需要 repository');
    this.repository = repository;
    this.broadcaster = broadcaster;
    this.instanceId = instanceId;
    this.onError = onError;
    this.subscribers = new Map();
    this.channels = new Map();
  }

  #report(err, context) {
    if (this.onError) this.onError(err, context);
    else console.error('[gateway] event-bus', context ?? '', err.code ?? err.message);
  }

  async publish(event) {
    this.#notify(event.taskId);
    if (!this.broadcaster) return;
    try {
      await this.broadcaster.publish(event.taskId, { eventId: event.eventId, origin: this.instanceId });
    } catch (err) {
      // 广播失败不回滚已提交事件；订阅方仍可通过 DB 回放补齐
      this.#report(err, 'broadcast');
    }
  }

  async history(taskId, { afterSeq = 0, limit } = {}) {
    return this.repository.listEvents(taskId, { afterSeq, limit });
  }

  async lastSeq(taskId) {
    return this.repository.lastEventSeq(taskId);
  }

  async subscribe(taskId, onEvent, { lastEventId, afterSeq, onError } = {}) {
    const initial = Number.isFinite(Number(afterSeq)) && Number(afterSeq) > 0
      ? Number(afterSeq)
      : parseSeq(lastEventId);
    const sub = {
      lastSeq: initial,
      onEvent,
      onError: onError ?? ((err) => this.#report(err, 'subscriber')),
      draining: false,
      dirty: false,
    };
    const set = this.subscribers.get(taskId) ?? new Set();
    set.add(sub);
    this.subscribers.set(taskId, set);

    await this.#ensureChannel(taskId);
    await this.#drain(taskId, sub);

    return () => {
      set.delete(sub);
      if (set.size === 0) {
        this.subscribers.delete(taskId);
        const unsubscribeChannel = this.channels.get(taskId);
        this.channels.delete(taskId);
        unsubscribeChannel?.();
      }
    };
  }

  async #ensureChannel(taskId) {
    if (!this.broadcaster || this.channels.has(taskId)) return;
    try {
      const unsubscribe = await this.broadcaster.subscribe(taskId, () => this.#notify(taskId));
      this.channels.set(taskId, unsubscribe);
    } catch (err) {
      // 广播层失败降级为纯 DB 回放；下一次订阅会重新尝试建立通道
      this.#report(err, 'subscribe');
    }
  }

  #notify(taskId) {
    const set = this.subscribers.get(taskId);
    if (!set) return;
    for (const sub of set) this.#drain(taskId, sub);
  }

  async #drain(taskId, sub) {
    if (sub.draining) {
      sub.dirty = true;
      return;
    }
    sub.draining = true;
    try {
      do {
        sub.dirty = false;
        const events = await this.repository.listEvents(taskId, { afterSeq: sub.lastSeq, limit: REPLAY_BATCH });
        for (const evt of events) {
          if (evt.seq <= sub.lastSeq) continue;
          sub.lastSeq = evt.seq;
          try {
            sub.onEvent(evt);
          } catch (err) {
            sub.onError(err);
          }
        }
        if (events.length === REPLAY_BATCH) sub.dirty = true;
      } while (sub.dirty);
    } catch (err) {
      sub.onError(err);
    } finally {
      sub.draining = false;
    }
  }
}
