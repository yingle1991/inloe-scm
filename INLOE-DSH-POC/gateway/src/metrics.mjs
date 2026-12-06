/**
 * 网关进程内指标（Prometheus 文本）。
 *
 * 只做计数与直方图，进程重启即清零；任务状态、进程池等“当前值”仍由 /metrics
 * 采集时从存储与运行时读取。仪表盘与告警样例见 docs/W2-A2-可观测性.md。
 */
export const TASK_LATENCY_BUCKETS = [5, 15, 30, 60, 120, 300, 600, 1200, 2400];
export const QUEUE_LATENCY_BUCKETS = [0.5, 1, 2, 5, 10, 30, 60, 120];
export const APPROVAL_LATENCY_BUCKETS = [1, 5, 15, 30, 60, 120, 300, 600, 1800, 3600];

const TERMINAL_OUTCOMES = {
  COMPLETED: 'completed',
  FAILED: 'failed',
  TIMEOUT: 'timeout',
  CANCELLED: 'cancelled',
};

function labelKey(labels) {
  return Object.keys(labels)
    .sort()
    .map((k) => `${k}=${labels[k]}`)
    .join(',');
}

function renderLabels(labels) {
  const entries = Object.entries(labels);
  if (entries.length === 0) return '';
  const escaped = entries.map(([k, v]) => `${k}="${String(v).replace(/\\/g, '\\\\').replace(/\n/g, '\\n').replace(/"/g, '\\"')}"`);
  return `{${escaped.join(',')}}`;
}

function seconds(value) {
  const n = Number(value);
  return Number.isFinite(n) && n >= 0 ? n : 0;
}

/**
 * 从 DSH session.event 的 assistant/message.usage 提取 token 计数。
 * DSH 0.2.2 用 camelCase；兼容部分网关回传的 snake_case 字段。
 */
export function extractTokenUsage(data) {
  const usage = data?.usage ?? data;
  if (!usage || typeof usage !== 'object') return null;
  const pick = (...keys) => {
    for (const key of keys) {
      const n = Number(usage[key]);
      if (Number.isFinite(n) && n >= 0) return n;
    }
    return 0;
  };
  const out = {
    input: pick('inputTokens', 'input_tokens', 'promptTokens', 'prompt_tokens'),
    output: pick('outputTokens', 'output_tokens', 'completionTokens', 'completion_tokens'),
    cache_read: pick('cacheReadTokens', 'cache_read_tokens', 'cachedTokens', 'prompt_cache_hit_tokens'),
    cache_write: pick('cacheWriteTokens', 'cache_write_tokens'),
    reasoning: pick('reasoningTokens', 'reasoning_tokens'),
  };
  return Object.values(out).some((n) => n > 0) ? out : null;
}

export class GatewayMetrics {
  constructor() {
    this.counters = new Map(); // name -> Map(seriesKey, { labels, value })
    this.histograms = new Map(); // name -> { help, buckets, series: Map(seriesKey, { labels, counts, sum, count }) }
    this.terminalSeen = new Set();
  }

  #counter(name, labels = {}, value = 1) {
    let series = this.counters.get(name);
    if (!series) {
      series = new Map();
      this.counters.set(name, series);
    }
    const key = labelKey(labels);
    const item = series.get(key) ?? { labels, value: 0 };
    item.value += value;
    series.set(key, item);
  }

  #histogram(name, buckets, value, labels = {}) {
    let hist = this.histograms.get(name);
    if (!hist) {
      hist = { buckets: [...buckets].sort((a, b) => a - b), series: new Map() };
      this.histograms.set(name, hist);
    }
    const key = labelKey(labels);
    const item = hist.series.get(key) ?? {
      labels,
      counts: hist.buckets.map(() => 0),
      sum: 0,
      count: 0,
    };
    const observed = seconds(value);
    hist.buckets.forEach((bound, idx) => {
      if (observed <= bound) item.counts[idx] += 1;
    });
    item.sum += observed;
    item.count += 1;
    hist.series.set(key, item);
  }

  recordTaskTerminal(task, to) {
    const outcome = TERMINAL_OUTCOMES[to];
    if (!outcome) return;
    if (this.terminalSeen.has(task.taskId)) return;
    this.terminalSeen.add(task.taskId);
    if (this.terminalSeen.size > 50000) this.terminalSeen.clear();
    const createdAt = Date.parse(task.createdAt ?? '');
    const changedAt = Date.parse(task.stateChangedAt ?? '');
    const duration = Number.isFinite(createdAt) && Number.isFinite(changedAt) ? (changedAt - createdAt) / 1000 : 0;
    this.#counter('gw_task_total', { outcome });
    this.#histogram('gw_task_duration_seconds', TASK_LATENCY_BUCKETS, duration, { outcome });
    if (task.errorCode) this.recordError(task.errorCode);
  }

  recordQueueWait(secondsValue) {
    this.#histogram('gw_task_queue_seconds', QUEUE_LATENCY_BUCKETS, secondsValue);
  }

  recordApproval({ decision, mode, waitSeconds = 0 }) {
    this.#counter('gw_approval_total', { decision, mode });
    this.#histogram('gw_approval_wait_seconds', APPROVAL_LATENCY_BUCKETS, waitSeconds, { mode });
  }

  recordRetry(reason) {
    this.#counter('gw_turn_retries_total', { reason });
  }

  recordSalvage(repairs = 0) {
    this.#counter('gw_result_salvage_total');
    if (Number.isFinite(repairs) && repairs > 0) this.#counter('gw_result_salvage_repairs_total', {}, repairs);
  }

  recordUsage(usage) {
    if (!usage) return;
    for (const [kind, value] of Object.entries(usage)) {
      if (Number.isFinite(value) && value > 0) this.#counter('gw_model_tokens_total', { kind }, value);
    }
  }

  recordError(code) {
    this.#counter('gw_errors_total', { code: String(code) });
  }

  render({ approvalsPending = 0, instance = null } = {}) {
    const lines = [];
    if (instance) {
      lines.push(
        '# HELP gw_instance_info Gateway instance info',
        '# TYPE gw_instance_info gauge',
        `gw_instance_info${renderLabels(instance)} 1`,
      );
    }
    lines.push(
      '# HELP gw_approvals_pending In-process approval waits',
      '# TYPE gw_approvals_pending gauge',
      `gw_approvals_pending ${Number.isFinite(approvalsPending) ? approvalsPending : 0}`,
    );
    const counterMeta = {
      gw_task_total: ['Tasks reached a terminal state', 'counter'],
      gw_approval_total: ['Approval decisions', 'counter'],
      gw_turn_retries_total: ['Automatic DSH turn retries', 'counter'],
      gw_result_salvage_total: ['Results adopted after delimiter repair', 'counter'],
      gw_result_salvage_repairs_total: ['Delimiters repaired across salvaged results', 'counter'],
      gw_model_tokens_total: ['Model tokens reported by DSH', 'counter'],
      gw_errors_total: ['Task errors by code', 'counter'],
    };
    for (const [name, [help, type]] of Object.entries(counterMeta)) {
      const series = this.counters.get(name);
      if (!series?.size) continue;
      lines.push(`# HELP ${name} ${help}`, `# TYPE ${name} ${type}`);
      for (const key of [...series.keys()].sort()) {
        const item = series.get(key);
        lines.push(`${name}${renderLabels(item.labels)} ${item.value}`);
      }
    }

    const histogramMeta = {
      gw_task_duration_seconds: ['End-to-end task duration by outcome', TASK_LATENCY_BUCKETS],
      gw_task_queue_seconds: ['Time from enqueue to execution start', QUEUE_LATENCY_BUCKETS],
      gw_approval_wait_seconds: ['Time from approval request to decision', APPROVAL_LATENCY_BUCKETS],
    };
    for (const [name, [help]] of Object.entries(histogramMeta)) {
      const hist = this.histograms.get(name);
      if (!hist?.series.size) continue;
      lines.push(`# HELP ${name} ${help}`, `# TYPE ${name} histogram`);
      for (const key of [...hist.series.keys()].sort()) {
        const item = hist.series.get(key);
        hist.buckets.forEach((bound, idx) => {
          lines.push(`${name}_bucket${renderLabels({ ...item.labels, le: bound })} ${item.counts[idx]}`);
        });
        lines.push(`${name}_bucket${renderLabels({ ...item.labels, le: '+Inf' })} ${item.count}`);
        lines.push(`${name}_sum${renderLabels(item.labels)} ${item.sum}`);
        lines.push(`${name}_count${renderLabels(item.labels)} ${item.count}`);
      }
    }
    return lines;
  }
}

export default GatewayMetrics;
