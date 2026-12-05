/**
 * 任务事件总线
 * 契约（对应文档 4.5）：seq 单调递增且连续、支持 Last-Event-ID 续传、事件体不含思维链。
 */
const BUFFER_LIMIT = 500;

export class TaskEventBus {
  constructor({ bufferLimit = BUFFER_LIMIT, onEvent = null } = {}) {
    this.bufferLimit = bufferLimit;
    this.onEvent = onEvent;
    this.seq = new Map();
    this.buffers = new Map();
    this.subscribers = new Map();
  }

  #id(taskId, seq) {
    return `evt_${taskId}_${String(seq).padStart(6, '0')}`;
  }

  emit(taskId, type, payload = {}) {
    const next = (this.seq.get(taskId) ?? 0) + 1;
    this.seq.set(taskId, next);

    const event = {
      eventId: this.#id(taskId, next),
      taskId,
      seq: next,
      type,
      at: new Date().toISOString(),
      payload,
    };

    const buf = this.buffers.get(taskId) ?? [];
    buf.push(event);
    if (buf.length > this.bufferLimit) buf.shift();
    this.buffers.set(taskId, buf);

    const subs = this.subscribers.get(taskId);
    if (subs) for (const sub of subs) sub(event);
    if (this.onEvent) this.onEvent(event);
    return event;
  }

  history(taskId, { afterSeq = 0 } = {}) {
    const buf = this.buffers.get(taskId) ?? [];
    return buf.filter((e) => e.seq > afterSeq);
  }

  lastSeq(taskId) {
    return this.seq.get(taskId) ?? 0;
  }

  subscribe(taskId, cb, { lastEventId } = {}) {
    const afterSeq = parseSeq(lastEventId);
    const replay = this.history(taskId, { afterSeq });
    for (const e of replay) cb(e);

    const set = this.subscribers.get(taskId) ?? new Set();
    set.add(cb);
    this.subscribers.set(taskId, set);

    return () => {
      set.delete(cb);
      if (set.size === 0) this.subscribers.delete(taskId);
    };
  }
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