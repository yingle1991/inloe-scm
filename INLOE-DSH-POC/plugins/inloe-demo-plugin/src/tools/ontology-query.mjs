/**
 * 招采本体只读检索：读取 gateway/ontology/procurement-ontology.json，
 * 为 DSH 插件提供本地工具实现（不联网、不写库、不依赖外部本体服务）。
 */
import { readFileSync } from 'node:fs'

const ONTOLOGY_URL = new URL('../../../../gateway/ontology/procurement-ontology.json', import.meta.url)
const ALLOWED_TYPES = new Set(['all', 'term', 'mapping', 'constraint', 'relation', 'evidence'])
const ALLOWED_PARAMS = new Set(['query', 'type', 'limit'])

let cached = null

function invalid(message) {
  const err = new Error(message)
  err.code = 'ONTOLOGY_INVALID_PARAM'
  return err
}

function loadOntology() {
  if (cached) return cached
  let parsed
  try {
    parsed = JSON.parse(readFileSync(ONTOLOGY_URL, 'utf8'))
  } catch (err) {
    const wrapped = new Error(`招采本体文件不可读：${err.code ?? err.message}`)
    wrapped.code = 'ONTOLOGY_UNAVAILABLE'
    throw wrapped
  }
  if (!parsed || !Array.isArray(parsed.entries)) {
    const err = new Error('招采本体文件格式非法：缺少 entries 数组')
    err.code = 'ONTOLOGY_UNAVAILABLE'
    throw err
  }
  cached = parsed
  return parsed
}

function scoreEntry(entry, q) {
  const ql = q.toLowerCase()
  const terms = [entry.id, entry.name, ...(entry.aliases || [])]
    .filter((value) => typeof value === 'string' && value.trim())
    .map((value) => value.toLowerCase())
  let score = 0
  for (const term of terms) {
    if (ql === term) score += 100
    else if (ql.includes(term)) score += 40 + Math.min(term.length, 20)
    else if (term.includes(ql) && ql.length >= 2) score += 25 + Math.min(ql.length, 20)
  }
  if (score === 0 && ql.length >= 2) {
    const haystack = [
      entry.id,
      entry.name,
      ...(entry.aliases || []),
      entry.definition,
      ...(entry.details || []),
    ]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
    if (haystack.includes(ql)) score += 15
  }
  return score
}

export function queryProcurementOntology(params = {}) {
  if (!params || typeof params !== 'object' || Array.isArray(params)) {
    throw invalid('params 应为对象')
  }
  for (const key of Object.keys(params)) {
    if (!ALLOWED_PARAMS.has(key)) throw invalid(`未知参数 ${key}（仅支持 query/type/limit）`)
  }
  const query = typeof params.query === 'string' ? params.query.trim() : ''
  if (!query) throw invalid('缺少必填参数 query')
  if (query.length > 200) throw invalid('参数 query 超长（上限 200 字符）')
  const type = params.type == null || params.type === '' ? 'all' : String(params.type)
  if (!ALLOWED_TYPES.has(type)) {
    throw invalid('参数 type 取值必须是 all/term/mapping/constraint/relation/evidence 之一')
  }
  const limit = params.limit == null ? 5 : Number(params.limit)
  if (!Number.isInteger(limit) || limit < 1 || limit > 20) {
    throw invalid('参数 limit 应为 1..20 的整数')
  }

  const ontology = loadOntology()
  const candidates = type === 'all'
    ? ontology.entries
    : ontology.entries.filter((entry) => entry.type === type)
  const scored = candidates
    .map((entry) => ({ entry, score: scoreEntry(entry, query) }))
    .filter((item) => item.score > 0)
    .sort((a, b) => b.score - a.score || a.entry.id.localeCompare(b.entry.id))
  const items = scored.slice(0, limit).map(({ entry }) => ({
    id: entry.id,
    type: entry.type,
    name: entry.name,
    aliases: entry.aliases ?? [],
    definition: entry.definition ?? '',
    details: entry.details ?? [],
    evidence: entry.evidence ?? [],
  }))
  return {
    source: 'inloe-procurement-ontology',
    ontologyId: ontology.ontologyId,
    ontologyName: ontology.name,
    version: ontology.version,
    query,
    type,
    limit,
    total: scored.length,
    items,
  }
}
