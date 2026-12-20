/**
 * 问数结果解析与归一化（M2）。
 * 模型只输出一个 JSON 对象；容忍代码围栏与前后缀文本，超长/未知字段一律收敛，
 * 保证网关落库的 bid-ask 结果有稳定形状供 Java 会话层渲染。
 */
import { normalizeBidAskActions } from './bidAskActions.mjs'

export const SCHEMA_VERSION = 'bid-ask/1.0'

const CITATION_KINDS = new Set(['clause', 'finding', 'document', 'data', 'knowledge'])

function text(value) {
  return typeof value === 'string' ? value.trim() : ''
}

function clip(value, max) {
  return value.length <= max ? value : value.slice(0, max)
}

function array(value) {
  return Array.isArray(value) ? value : []
}

/** 从模型最终文本中提取第一个完整 JSON 对象；失败返回 null。 */
export function parseBidAskAnswer(raw) {
  if (typeof raw !== 'string') return null
  let source = raw.trim()
  const fenced = source.match(/```(?:json)?\s*([\s\S]*?)```/i)
  if (fenced) source = fenced[1].trim()
  const start = source.indexOf('{')
  if (start < 0) return null
  let depth = 0
  let inString = false
  let escaped = false
  for (let i = start; i < source.length; i += 1) {
    const ch = source[i]
    if (inString) {
      if (escaped) escaped = false
      else if (ch === '\\') escaped = true
      else if (ch === '"') inString = false
      continue
    }
    if (ch === '"') inString = true
    else if (ch === '{') depth += 1
    else if (ch === '}') {
      depth -= 1
      if (depth === 0) {
        try {
          const parsed = JSON.parse(source.slice(start, i + 1))
          return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null
        } catch {
          return null
        }
      }
    }
  }
  return null
}

export function normalizeBidAskResult(raw, { task } = {}) {
  const src = raw && typeof raw === 'object' ? raw : {}
  const answer = clip(text(src.answer).replace(/\\r\\n|\\n/g, '\n').replace(/\\t/g, '\t'), 4000)
  const seen = new Set()
  const citations = []
  for (const item of array(src.citations)) {
    if (!item || typeof item !== 'object') continue
    const kind = text(item.kind)
    if (!CITATION_KINDS.has(kind)) continue
    const id = clip(text(item.id) || (kind === 'data' ? text(item.trace_id) : ''), 64)
    if (!id) continue
    const key = `${kind}:${id}`
    if (seen.has(key)) continue
    seen.add(key)
    citations.push({
      kind,
      id,
      title: clip(text(item.title), 120),
      locator: clip(text(item.locator), 200),
      quote: clip(text(item.quote), 200),
    })
    if (citations.length >= 20) break
  }
  const dataMeta = []
  for (const item of array(src.dataMeta)) {
    if (!item || typeof item !== 'object') continue
    dataMeta.push({
      trace_id: clip(text(item.trace_id), 64),
      data_as_of: clip(text(item.data_as_of), 40),
      mask_level: clip(text(item.mask_level), 20),
      scope: clip(text(item.scope), 80),
    })
    if (dataMeta.length >= 10) break
  }
  const usedTools = []
  for (const item of array(src.usedTools)) {
    const name = clip(text(item), 64)
    if (name && !usedTools.includes(name)) usedTools.push(name)
    if (usedTools.length >= 20) break
  }
  const limits = array(src.limits)
    .map((item) => clip(text(item), 300))
    .filter(Boolean)
    .slice(0, 10)

  const result = {
    schemaVersion: SCHEMA_VERSION,
    taskId: text(src.taskId) || task?.taskId || '',
    status: answer && src.status !== 'failed' ? 'succeeded' : 'failed',
    answer,
    citations,
    dataMeta,
    usedTools,
    limits,
    actions: normalizeBidAskActions(src.actions),
  }
  if (!answer && limits.length === 0) {
    limits.push('模型未返回可读答案，请重试或换个问法')
  }
  for (const key of ['errorCode', 'promptVersion', 'generatedBy', 'elapsedMs']) {
    if (src[key] !== undefined) result[key] = src[key]
  }
  return result
}
