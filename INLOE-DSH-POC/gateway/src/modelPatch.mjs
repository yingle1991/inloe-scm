/**
 * 把前端配置的 OpenAI 兼容服务商写入 DSH profile 的 cordis.patch.yml。
 *
 * 只写非敏感字段（端点、模型、apiKeyEnv 名），Key 由子进程环境注入。
 * 使用固定标记包裹生成区，保留用户 patch 的其余内容；内容未变化时不写盘。
 */
import { mkdir, readFile, rename, writeFile } from 'node:fs/promises';
import path from 'node:path';

const BEGIN = '# >>> inloe-model-providers (generated; do not edit)';
const END = '# <<< inloe-model-providers';

const q = (value) => JSON.stringify(String(value ?? ''));

// OpenAI 兼容网关默认输出上限常为 8K–16K token；大标书的结果 JSON 会超限被截断。
// 显式下发 max_tokens 让上游按 64K 输出，避免 tool 参数在中途被切断。
const MODEL_MAX_TOKENS = positiveInt(process.env.INLOE_MODEL_MAX_TOKENS, 65536);

// 长思考流式读空闲上限：DSH 默认 5 分钟，等满时任务往往已超时，来不及切备用模型。
// 空闲达到上限会按 TIMEOUT 进入 DSH 重试/上报，网关再把剩余时间交给备用服务商。
const MODEL_STREAM_IDLE_TIMEOUT_MS = positiveInt(process.env.INLOE_MODEL_STREAM_IDLE_TIMEOUT_MS, 90_000);
const MODEL_HTTP_TIMEOUT_MS = positiveInt(process.env.INLOE_MODEL_HTTP_TIMEOUT_MS, 0);
const MODEL_RETRY_MAX_RETRIES = nonNegativeInt(process.env.INLOE_MODEL_RETRY_MAX_RETRIES, 1);
const MODEL_RETRY_INITIAL_DELAY_MS = positiveInt(process.env.INLOE_MODEL_RETRY_INITIAL_DELAY_MS, 500);
const MODEL_RETRY_MAX_DELAY_MS = positiveInt(process.env.INLOE_MODEL_RETRY_MAX_DELAY_MS, 5000);

function positiveInt(raw, fallback) {
  const value = Number(raw);
  return Number.isInteger(value) && value > 0 ? value : fallback;
}

function nonNegativeInt(raw, fallback) {
  const value = Number(raw);
  return Number.isInteger(value) && value >= 0 ? value : fallback;
}

export function renderModelPatch(providers) {
  if (!providers || providers.length === 0) return '';
  const lines = [
    BEGIN,
    '- id: llm-pi-ai',
    '  config:',
    '    providers:',
  ];
  for (const provider of providers) {
    lines.push(`      ${provider.providerId}:`);
    lines.push(`        displayName: ${q(provider.displayName)}`);
    lines.push(`        apiKeyEnv: ${provider.apiKeyEnv}`);
    lines.push('        api: openai-completions');
    lines.push(`        baseURL: ${q(provider.baseUrl)}`);
    lines.push(`        streamIdleTimeoutMs: ${MODEL_STREAM_IDLE_TIMEOUT_MS}`);
    if (MODEL_HTTP_TIMEOUT_MS > 0) lines.push(`        timeoutMs: ${MODEL_HTTP_TIMEOUT_MS}`);
    lines.push('        retryPolicy:');
    lines.push('          mode: normal');
    lines.push(`          maxRetries: ${MODEL_RETRY_MAX_RETRIES}`);
    lines.push('          backoff:');
    lines.push(`            initialDelayMs: ${MODEL_RETRY_INITIAL_DELAY_MS}`);
    lines.push(`            maxDelayMs: ${MODEL_RETRY_MAX_DELAY_MS}`);
    lines.push('            jitterRatio: 0.1');
    lines.push('        models:');
    for (const model of provider.models) {
      lines.push(`          - id: ${q(model)}`);
      lines.push(`            maxTokens: ${MODEL_MAX_TOKENS}`);
      // 第三方网关不是 OpenAI 官方端点，自动探测会发 max_completion_tokens；
      // DeepSeek 系网关只认 max_tokens。
      lines.push('            compat:');
      lines.push('              maxTokensField: max_tokens');
    }
  }
  lines.push(END);
  return lines.join('\n');
}

export function mergePatchContent(current, block) {
  const text = current ?? '';
  const begin = text.indexOf(BEGIN);
  const end = text.indexOf(END);
  if (begin >= 0 && end > begin) {
    const after = text.slice(end + END.length).replace(/^\r?\n/, '');
    const before = text.slice(0, begin);
    if (!block) return (before + after).replace(/\n{3,}/g, '\n\n');
    return before + block + '\n' + after;
  }
  if (!block) return text;
  const base = text.length > 0 && !text.endsWith('\n') ? text + '\n' : text;
  return base + block + '\n';
}

const writeQueues = new Map();

async function writeAtomic(file, content) {
  const tmp = `${file}.tmp-${process.pid}-${Date.now()}`;
  await writeFile(tmp, content, 'utf8');
  await rename(tmp, file);
}

/**
 * 同步生成区；返回 true 表示确实写盘。
 * profileDir 不存在时跳过（DSH_HOME 尚未初始化）。
 */
export async function syncModelPatch({ dshHome, profile = 'sdk', providers = [] } = {}) {
  if (!dshHome) return false;
  const dir = path.join(dshHome, 'profiles', profile);
  const file = path.join(dir, 'cordis.patch.yml');
  const block = renderModelPatch(providers);
  const previous = writeQueues.get(file) ?? Promise.resolve();
  const task = previous
    .catch(() => {})
    .then(async () => {
      let current;
      try {
        current = await readFile(file, 'utf8');
      } catch (err) {
        if (err.code === 'ENOENT') return false;
        throw err;
      }
      const next = mergePatchContent(current, block);
      if (next === current) return false;
      await mkdir(dir, { recursive: true });
      await writeAtomic(file, next);
      return true;
    });
  writeQueues.set(file, task);
  try {
    return await task;
  } finally {
    if (writeQueues.get(file) === task) writeQueues.delete(file);
  }
}

export { BEGIN as MODEL_PATCH_BEGIN, END as MODEL_PATCH_END };
