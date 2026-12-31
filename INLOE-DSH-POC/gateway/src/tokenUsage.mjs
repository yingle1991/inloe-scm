/**
 * 网关 Token 用量上报：批量、异步、失败重试，不阻塞任务执行。
 * 走 Java 内部接口 /internal/token-usage/ingest，鉴权头 X-Internal-Token。
 */
const MAX_TEXT = 512;

function field(value, maxLength) {
  if (value == null) return null;
  const text = String(value).trim();
  if (!text) return null;
  return text.length > maxLength ? text.slice(0, maxLength) : text;
}

function token(value) {
  const n = Number(value);
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0;
}

export function taskUsageEntry(task, usage, meta = {}, occurredAt = new Date().toISOString()) {
  if (!task || !usage) return null;
  const tenantId = field(task.tenantId, 26);
  if (!tenantId) return null;
  const input = token(usage.input);
  const output = token(usage.output);
  const cacheRead = token(usage.cache_read ?? usage.cacheRead);
  const cacheWrite = token(usage.cache_write ?? usage.cacheWrite);
  const reasoning = token(usage.reasoning);
  if (input + output + cacheRead + cacheWrite <= 0) return null;

  const taskId = field(task.taskId, 64);
  const sessionId = field(meta.sessionId ?? `sess_${taskId ?? 'unknown'}`, 128);
  const providerId = field(meta.provider ?? task.context?.modelProviderId ?? 'custom', 32);
  const model = field(meta.model ?? task.context?.model ?? 'unknown', 128);
  const messageId = field(meta.messageId, 64);
  const turn = meta.turn == null ? '' : String(meta.turn);
  const step = meta.step == null ? '' : String(meta.step);
  const rawKey = [
    taskId ?? '',
    sessionId ?? '',
    `t${turn}s${step}`,
    messageId ?? '',
  ].join(':');
  const eventKey = rawKey.length <= MAX_TEXT ? rawKey : rawKey.slice(0, MAX_TEXT);

  return {
    source: 'gateway_task',
    tenantId,
    userId: field(task.createdBy, 64),
    orgId: field(task.orgId, 32),
    projectId: field(task.projectId, 32),
    taskId,
    sessionId,
    agentProfile: field(task.agentProfile, 64),
    providerId,
    model,
    inputTokens: input,
    outputTokens: output,
    cacheReadTokens: cacheRead,
    cacheWriteTokens: cacheWrite,
    reasoningTokens: reasoning,
    eventKey,
    occurredAt,
  };
}

export class TokenUsageReporter {
  constructor({
    baseUrl,
    secret,
    fetchImpl = globalThis.fetch,
    batchSize = 50,
    flushIntervalMs = 5000,
    retryBaseMs = flushIntervalMs,
    retryMaxMs = 60000,
    maxQueue = 2000,
    logger = console,
  } = {}) {
    this.baseUrl = String(baseUrl ?? '').replace(/\/+$/, '');
    this.secret = secret ?? '';
    this.fetchImpl = fetchImpl;
    this.batchSize = Math.max(1, Number(batchSize) || 50);
    this.flushIntervalMs = Math.max(10, Number(flushIntervalMs) || 5000);
    this.retryBaseMs = Math.max(10, Number(retryBaseMs) || this.flushIntervalMs);
    this.retryMaxMs = Math.max(this.retryBaseMs, Number(retryMaxMs) || 60000);
    this.maxQueue = Math.max(this.batchSize, Number(maxQueue) || 2000);
    this.logger = logger;
    this.queue = [];
    this.timer = null;
    this.inFlight = null;
    this.attempts = 0;
    this.dropped = 0;
  }

  get enabled() {
    return Boolean(this.baseUrl && this.secret && typeof this.fetchImpl === 'function');
  }

  record(entry) {
    if (!this.enabled || !entry) return false;
    if (this.queue.length >= this.maxQueue) {
      this.queue.shift();
      this.dropped += 1;
    }
    this.queue.push(entry);
    if (this.queue.length >= this.batchSize) this.#schedule(0, true);
    else this.#schedule(this.flushIntervalMs);
    return true;
  }

  #schedule(delay, replace = false) {
    if (this.timer) {
      if (!replace) return;
      clearTimeout(this.timer);
      this.timer = null;
    }
    this.timer = setTimeout(() => {
      this.timer = null;
      this.flush().catch(() => {});
    }, delay);
    this.timer.unref?.();
  }

  async flush() {
    if (!this.enabled) return { sent: 0, dropped: 0 };
    if (this.inFlight) return this.inFlight;
    this.inFlight = this.#drain().finally(() => {
      this.inFlight = null;
      if (this.queue.length > 0 && !this.timer) this.#schedule(this.flushIntervalMs);
    });
    return this.inFlight;
  }

  async #drain() {
    let sent = 0;
    let dropped = 0;
    while (this.queue.length > 0) {
      const batch = this.queue.slice(0, this.batchSize);
      let response;
      try {
        response = await this.fetchImpl(`${this.baseUrl}/internal/token-usage/ingest`, {
          method: 'POST',
          headers: {
            'content-type': 'application/json',
            'X-Internal-Token': this.secret,
          },
          body: JSON.stringify({ items: batch }),
        });
      } catch (err) {
        this.#retryLater(err, batch.length);
        return { sent, dropped };
      }
      if (response.ok) {
        this.queue.splice(0, batch.length);
        sent += batch.length;
        this.attempts = 0;
        continue;
      }
      let detail = '';
      try {
        detail = await response.text();
      } catch {
        detail = '';
      }
      const message = `HTTP ${response.status}${detail ? ` ${detail.slice(0, 160)}` : ''}`;
      if (response.status === 429 || response.status >= 500) {
        this.#retryLater(new Error(message), batch.length);
        return { sent, dropped };
      }
      // 4xx 业务校验失败或凭据错误：重试不会成功，丢弃该批避免毒化队列
      this.queue.splice(0, batch.length);
      dropped += batch.length;
      this.logger?.error?.(`[gateway:tokens] 上报被拒绝，已丢弃 ${batch.length} 条：${message}`);
    }
    return { sent, dropped };
  }

  #retryLater(err, count) {
    this.attempts += 1;
    const delay = Math.min(this.retryMaxMs, this.retryBaseMs * 2 ** Math.min(this.attempts - 1, 6));
    this.logger?.warn?.(
      `[gateway:tokens] 上报 ${count} 条失败，${delay}ms 后重试（第 ${this.attempts} 次）：${err?.code ?? err?.message ?? err}`,
    );
    this.#schedule(delay, true);
  }
}
