#!/usr/bin/env node
/**
 * 批次 C：zc-mcp-gateway 招采存量数据 → INLOE Java 一次性迁移。
 *
 * 设计约束：
 * - 只读源库与源目录，不改 zc 仓库；
 * - 以 migration_id_map 做幂等，重跑不产生重复行；
 * - 文件先上传 MinIO 并做 sha256 校验，再在同一事务写六张表；
 * - 迁移报告留档，含行数比对、定位回查与产物下载校验。
 *
 * 用法：
 *   node --no-warnings scripts/migrate-bid-history.mjs \
 *     --source-db /path/to/zc/data/bid/bid.db \
 *     --tenant tenant_001 \
 *     [--backup-dir /path/to/backup] [--dry-run] [--report docs/migrations/xxx.json]
 *
 * 环境变量（不写进仓库）：
 *   MIGRATION_DB_HOST/PORT/USER/PASSWORD/NAME（默认 127.0.0.1:3307 root/inloe）
 *   INLOE_OBJECT_STORAGE_ENDPOINT|PUBLIC_ENDPOINT、ACCESS_KEY、SECRET_KEY、BUCKET
 */
import { createHash, createHmac, randomBytes } from 'node:crypto';
import { createRequire } from 'node:module';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const requireFromGateway = createRequire(path.join(ROOT, 'gateway', 'package.json'));
const mysql = requireFromGateway('mysql2/promise');

const SOURCE_SYSTEM = 'zc-mcp-gateway';
const PREFIX = {
  project: 'prj_', document: 'doc_', block: 'blk_',
  clause: 'clc_', finding: 'fnd_', artifact: 'art_'
};
const TARGET_TABLE = {
  project: 'bid_project', document: 'bid_document', block: 'bid_block',
  clause: 'bid_clause', finding: 'bid_finding', artifact: 'bid_artifact'
};
const SOURCE_TABLE = Object.fromEntries(
  Object.entries(TARGET_TABLE).map(([k, v]) => [v, k]));

function parseArgs(argv) {
  const args = {
    tenant: 'tenant_001',
    report: null,
    backupDir: null,
    dryRun: false,
    sourceDb: null
  };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const next = () => {
      const v = argv[++i];
      if (v == null) throw new Error(`参数 ${a} 缺少值`);
      return v;
    };
    if (a === '--source-db') args.sourceDb = next();
    else if (a === '--tenant') args.tenant = next();
    else if (a === '--report') args.report = next();
    else if (a === '--backup-dir') args.backupDir = next();
    else if (a === '--dry-run') args.dryRun = true;
    else if (a === '--help' || a === '-h') args.help = true;
    else throw new Error(`未知参数：${a}`);
  }
  if (args.help) {
    console.log(`用法：node --no-warnings scripts/migrate-bid-history.mjs --source-db <bid.db> [--tenant tenant_001] [--backup-dir DIR] [--dry-run] [--report FILE]`);
    process.exit(0);
  }
  if (!args.sourceDb) throw new Error('缺少 --source-db');
  args.sourceDb = path.resolve(args.sourceDb);
  if (!fs.existsSync(args.sourceDb)) throw new Error(`源库不存在：${args.sourceDb}`);
  if (!args.report) {
    const stamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
    args.report = path.join(ROOT, 'docs', 'migrations', `bid-history-${stamp}.json`);
  }
  return args;
}

const sha256 = (buf) => createHash('sha256').update(buf).digest('hex');
const emptySha = sha256(Buffer.alloc(0));

function formatDateTime(value) {
  if (!value) return null;
  const m = String(value).match(/^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2})/);
  return m ? `${m[1]} ${m[2]}.000` : null;
}

function truncate(value, max, warnings, label) {
  if (value == null) return null;
  const s = String(value);
  if (s.length <= max) return s;
  warnings.add(`${label} 超过 ${max} 字符，已截断 ${s.length - max} 字符`);
  return s.slice(0, max);
}

function newId(table) {
  return PREFIX[table] + randomBytes(11).toString('hex');
}

function extensionOf(name) {
  const ext = path.extname(name || '').toLowerCase();
  return ext && ext.length <= 8 ? ext : '';
}

function contentTypeOf(doc) {
  const ext = extensionOf(doc.stored_name || doc.name);
  const byExt = {
    '.pdf': 'application/pdf',
    '.docx': 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    '.xlsx': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    '.doc': 'application/msword',
    '.xls': 'application/vnd.ms-excel',
    '.txt': 'text/plain',
    '.md': 'text/markdown'
  };
  if (byExt[ext]) return byExt[ext];
  return doc.mime && doc.mime.includes('/') ? doc.mime : 'application/octet-stream';
}

function documentStatus(zcStatus, warnings, sourceId) {
  switch (zcStatus) {
    case 'parsed':
    case 'categorized':
      return { status: 'READY', parseStatus: 'PARSED' };
    case 'stored':
      return { status: 'READY', parseStatus: 'STORED' };
    case 'failed':
    case 'error':
      return { status: 'FAILED', parseStatus: 'FAILED' };
    default:
      warnings?.add(`document ${sourceId} 状态 ${zcStatus} 未识别，按 READY/STORED 迁移`);
      return { status: 'READY', parseStatus: 'STORED' };
  }
}

function artifactContentType(name) {
  return contentTypeOf({ name, stored_name: name });
}

// ---------------------------------------------------------------------------
// MinIO / S3 SigV4（仅 PUT/HEAD/GET，避免为一次性迁移引入常驻依赖）
// ---------------------------------------------------------------------------
class S3 {
  constructor({ endpoint, accessKey, secretKey, bucket }) {
    this.endpoint = endpoint.replace(/\/+$/, '');
    this.accessKey = accessKey;
    this.secretKey = secretKey;
    this.bucket = bucket;
    this.region = 'us-east-1';
  }

  canonicalUri(keyPath) {
    const parts = keyPath.split('/').filter(Boolean).map(encodeURIComponent);
    return '/' + parts.join('/');
  }

  async request(method, keyPath, body = Buffer.alloc(0), headers = {}) {
    const url = new URL(this.endpoint + this.canonicalUri(keyPath));
    const payload = Buffer.isBuffer(body) ? body : Buffer.from(body);
    const payloadHash = method === 'GET' || method === 'HEAD' || payload.length === 0
      ? emptySha : sha256(payload);
    const amzDate = new Date().toISOString().replace(/[:-]|\.\d{3}/g, '');
    const dateStamp = amzDate.slice(0, 8);
    const all = {
      host: url.host,
      'x-amz-content-sha256': payloadHash,
      'x-amz-date': amzDate,
      ...headers
    };
    const names = Object.keys(all).map((h) => h.toLowerCase()).sort();
    const lowered = Object.fromEntries(Object.entries(all).map(([k, v]) => [k.toLowerCase(), String(v)]));
    const canonicalHeaders = names.map((h) => `${h}:${lowered[h].trim()}\n`).join('');
    const signedHeaders = names.join(';');
    const canonicalRequest = [method, url.pathname, '', canonicalHeaders, signedHeaders, payloadHash].join('\n');
    const scope = `${dateStamp}/${this.region}/s3/aws4_request`;
    const stringToSign = ['AWS4-HMAC-SHA256', amzDate, scope, sha256(Buffer.from(canonicalRequest))].join('\n');
    const hmac = (key, data) => createHmac('sha256', key).update(data).digest();
    const key = hmac(hmac(hmac(hmac(`AWS4${this.secretKey}`, dateStamp), this.region), 's3'), 'aws4_request');
    const signature = createHmac('sha256', key).update(stringToSign).digest('hex');
    const authorization = `AWS4-HMAC-SHA256 Credential=${this.accessKey}/${scope}, `
      + `SignedHeaders=${signedHeaders}, Signature=${signature}`;
    const response = await fetch(url, {
      method,
      headers: { ...all, Authorization: authorization },
      body: method === 'GET' || method === 'HEAD' ? undefined : payload
    });
    return response;
  }

  async ensureBucket() {
    const head = await this.request('HEAD', this.bucket);
    if (head.status === 200) return;
    if (head.status !== 404) throw new Error(`MinIO 桶探测失败：HTTP ${head.status} ${this.bucket}`);
    const put = await this.request('PUT', this.bucket);
    if (put.status !== 200) throw new Error(`MinIO 建桶失败：HTTP ${put.status} ${this.bucket}`);
  }

  async put(key, buffer, contentType, contentSha) {
    const response = await this.request('PUT', `${this.bucket}/${key}`, buffer, {
      'content-type': contentType,
      'x-amz-meta-sha256': contentSha
    });
    if (response.status !== 200) {
      throw new Error(`MinIO 上传失败：HTTP ${response.status} ${key}`);
    }
    return response.headers.get('etag');
  }

  async head(key) {
    const response = await this.request('HEAD', `${this.bucket}/${key}`);
    if (response.status !== 200) throw new Error(`MinIO HEAD 失败：HTTP ${response.status} ${key}`);
    return {
      size: Number(response.headers.get('content-length')),
      sha256: response.headers.get('x-amz-meta-sha256'),
      etag: (response.headers.get('etag') || '').replaceAll('"', '')
    };
  }

  async get(key, maxBytes = 64 * 1024 * 1024) {
    const response = await this.request('GET', `${this.bucket}/${key}`);
    if (response.status !== 200) throw new Error(`MinIO GET 失败：HTTP ${response.status} ${key}`);
    const buf = Buffer.from(await response.arrayBuffer());
    if (buf.length > maxBytes) throw new Error(`对象超过下载校验上限：${key}`);
    return buf;
  }
}

// ---------------------------------------------------------------------------
// 主流程
// ---------------------------------------------------------------------------
async function main() {
  const startedAt = Date.now();
  const args = parseArgs(process.argv.slice(2));
  const sourceDir = path.dirname(args.sourceDb);
  const sourceFiles = path.join(sourceDir, 'files');
  const sourceArtifacts = path.join(sourceDir, 'artifacts');
  const warnings = new Set();
  const report = {
    generatedAt: new Date().toISOString(),
    source: {
      system: SOURCE_SYSTEM,
      db: args.sourceDb,
      filesDir: sourceFiles,
      artifactsDir: sourceArtifacts
    },
    target: { tenantId: args.tenant, database: null },
    backup: null,
    sourceCounts: {},
    mappings: [],
    uploads: [],
    database: {},
    validation: {},
    warnings: [],
    dryRun: args.dryRun
  };

  const db = new DatabaseSync(args.sourceDb, { readOnly: true });
  const all = (sql, ...params) => db.prepare(sql).all(...params);
  const one = (sql, ...params) => db.prepare(sql).get(...params);
  const projects = all('SELECT * FROM project ORDER BY created_at, id');
  const documents = all('SELECT * FROM document ORDER BY created_at, id');
  const blocks = all('SELECT * FROM block ORDER BY document_id, seq');
  const clauses = all('SELECT * FROM clause ORDER BY document_id, seq, id');
  const findings = all('SELECT * FROM finding ORDER BY created_at, id');
  const artifacts = all('SELECT * FROM artifact ORDER BY created_at, id');
  for (const [name, rows] of Object.entries({ project: projects, document: documents, block: blocks, clause: clauses, finding: findings, artifact: artifacts })) {
    report.sourceCounts[name] = rows.length;
  }
  console.log(`源库：项目 ${projects.length}、文件 ${documents.length}、块 ${blocks.length}、条款 ${clauses.length}、结论 ${findings.length}、产物 ${artifacts.length}`);

  // 引用完整性前置校验：宁可中止，不静默丢行
  const projectIds = new Set(projects.map((p) => p.id));
  const documentIds = new Set(documents.map((d) => d.document_id ?? d.id));
  const clauseIds = new Set(clauses.map((c) => c.id));
  const orphans = [];
  for (const d of documents) if (!projectIds.has(d.project_id)) orphans.push(`document ${d.id} → project ${d.project_id}`);
  for (const b of blocks) {
    if (!projectIds.has(b.project_id)) orphans.push(`block ${b.id} → project ${b.project_id}`);
    if (!documentIds.has(b.document_id)) orphans.push(`block ${b.id} → document ${b.document_id}`);
  }
  for (const c of clauses) {
    if (!projectIds.has(c.project_id)) orphans.push(`clause ${c.id} → project ${c.project_id}`);
    if (!documentIds.has(c.document_id)) orphans.push(`clause ${c.id} → document ${c.document_id}`);
  }
  for (const f of findings) {
    if (!projectIds.has(f.project_id)) orphans.push(`finding ${f.id} → project ${f.project_id}`);
    if (f.document_id && !documentIds.has(f.document_id)) orphans.push(`finding ${f.id} → document ${f.document_id}`);
    if (f.clause_id && !clauseIds.has(f.clause_id)) orphans.push(`finding ${f.id} → clause ${f.clause_id}`);
  }
  if (orphans.length) {
    throw new Error(`源库存在 ${orphans.length} 条悬挂引用，已中止：\n` + orphans.slice(0, 20).join('\n'));
  }

  if (args.dryRun) {
    console.log('dry-run：仅校验源库，不写 MinIO / MySQL');
    report.database = { skipped: true };
    report.validation = { skipped: true };
    writeReport(args.report, report);
    return;
  }

  if (args.backupDir) {
    const dir = path.resolve(args.backupDir);
    fs.mkdirSync(dir, { recursive: true });
    const backup = { dir, db: path.join(dir, path.basename(args.sourceDb)) };
    fs.copyFileSync(args.sourceDb, backup.db);
    for (const suffix of ['-wal', '-shm']) {
      const sidecar = `${args.sourceDb}${suffix}`;
      if (fs.existsSync(sidecar)) {
        fs.copyFileSync(sidecar, `${backup.db}${suffix}`);
        backup[`db${suffix}`] = `${backup.db}${suffix}`;
      }
    }
    for (const [name, src] of [['files', sourceFiles], ['artifacts', sourceArtifacts]]) {
      if (!fs.existsSync(src)) continue;
      const dst = path.join(dir, name);
      fs.cpSync(src, dst, { recursive: true });
      backup[name] = dst;
    }
    report.backup = backup;
    console.log(`源数据已备份：${dir}`);
  }

  const dbConfig = {
    host: process.env.MIGRATION_DB_HOST || '127.0.0.1',
    port: Number(process.env.MIGRATION_DB_PORT || 3307),
    user: process.env.MIGRATION_DB_USER || 'root',
    password: process.env.MIGRATION_DB_PASSWORD ?? '',
    database: process.env.MIGRATION_DB_NAME || 'inloe',
    charset: 'utf8mb4',
    timezone: 'Z'
  };
  report.target.database = `${dbConfig.user}@${dbConfig.host}:${dbConfig.port}/${dbConfig.database}`;

  const endpoint = process.env.MIGRATION_S3_ENDPOINT
    || process.env.INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT
    || process.env.INLOE_OBJECT_STORAGE_ENDPOINT;
  const accessKey = process.env.INLOE_OBJECT_STORAGE_ACCESS_KEY;
  const secretKey = process.env.INLOE_OBJECT_STORAGE_SECRET_KEY;
  const bucket = process.env.INLOE_OBJECT_STORAGE_BUCKET || 'inloe-staging';
  if (!endpoint || !accessKey || !secretKey) {
    throw new Error('缺少对象存储环境变量：INLOE_OBJECT_STORAGE_ENDPOINT/ACCESS_KEY/SECRET_KEY');
  }
  const s3 = new S3({ endpoint, accessKey, secretKey, bucket });

  const conn = await mysql.createConnection(dbConfig);
  const mapping = new Map();
  try {
    const [mapRows] = await conn.query('SELECT * FROM migration_id_map WHERE source_system = ?', [SOURCE_SYSTEM]);
    for (const row of mapRows) {
      if (row.tenant_id !== args.tenant) {
        throw new Error(`映射表存在其他租户 ${row.tenant_id} 的迁移记录，拒绝与 ${args.tenant} 混用`);
      }
      mapping.set(`${row.source_table}|${row.source_id}`, row);
    }
    const idFor = (table, sourceId) => {
      const key = `${table}|${sourceId}`;
      const hit = mapping.get(key);
      if (hit) return hit.target_id;
      const id = newId(table);
      mapping.set(key, { source_table: table, source_id: sourceId, target_table: TARGET_TABLE[table], target_id: id });
      return id;
    };

    const projectMap = new Map();
    const projectRows = [];
    for (const p of projects) {
      const targetId = idFor('project', p.id);
      projectMap.set(p.id, targetId);
      projectRows.push({
        source: p,
        targetId,
        stage: ['tender', 'evaluating', 'awarded', 'archived'].includes(p.stage) ? p.stage : 'tender'
      });
      if (!['tender', 'evaluating', 'awarded', 'archived'].includes(p.stage)) {
        warnings.add(`项目 ${p.id} 阶段 ${p.stage} 未识别，按 tender 迁移`);
      }
    }
    const documentMap = new Map();
    for (const d of documents) documentMap.set(d.id, idFor('document', d.id));
    const artifactMap = new Map();
    for (const a of artifacts) artifactMap.set(a.id, idFor('artifact', a.id));

    // 1) 对象存储：先上传并校验，失败则不写库
    console.log('上传文件与产物到 MinIO …');
    await s3.ensureBucket();
    const uploadItems = [
      ...documents.map((d) => ({ type: 'document', row: d, id: documentMap.get(d.id) })),
      ...artifacts.map((a) => ({ type: 'artifact', row: a, id: artifactMap.get(a.id) }))
    ];
    for (const item of uploadItems) {
      const row = item.row;
      const sourcePath = path.join(item.type === 'document' ? sourceFiles : sourceArtifacts, row.stored_name);
      if (!fs.existsSync(sourcePath)) throw new Error(`源文件缺失：${sourcePath}`);
      const buffer = fs.readFileSync(sourcePath);
      const digest = sha256(buffer);
      if (row.sha256 && digest !== row.sha256) {
        throw new Error(`${item.type} ${row.id} 源文件 sha256 与库记录不一致`);
      }
      if (row.size_bytes != null && buffer.length !== row.size_bytes) {
        throw new Error(`${item.type} ${row.id} 源文件大小与库记录不一致`);
      }
      const projectId = projectMap.get(row.project_id);
      const ext = extensionOf(row.stored_name || row.name);
      const key = item.type === 'document'
        ? `${args.tenant}/${projectId}/_incoming/${item.id}${ext}`
        : `${args.tenant}/${projectId}/artifacts/${item.id}${ext}`;
      const contentType = item.type === 'document'
        ? contentTypeOf(row)
        : artifactContentType(row.name);
      await s3.put(key, buffer, contentType, digest);
      const head = await s3.head(key);
      if (head.size !== buffer.length || head.sha256 !== digest) {
        throw new Error(`MinIO 校验失败：${key} size=${head.size} sha=${head.sha256}`);
      }
      const downloaded = await s3.get(key);
      const downloadSha = sha256(downloaded);
      if (downloadSha !== digest) throw new Error(`MinIO 回读校验失败：${key}`);
      report.uploads.push({
        type: item.type, sourceId: row.id, targetId: item.id, key,
        sizeBytes: buffer.length, sha256: digest, verified: true, downloadVerified: true
      });
      console.log(`  ${item.type} ${row.id} → ${key}（${buffer.length} B）`);
    }

    // 2) 数据库：单事务写入六张表 + 映射，任何失败整体回滚
    console.log('写入 Java 六张表 …');
    await conn.beginTransaction();
    const stats = Object.fromEntries(Object.keys(TARGET_TABLE).map((k) => [k, { upserted: 0 }]));
    const put = async (table, id, projectId, columns, values) => {
      const sql = `INSERT INTO ${table} (${columns.join(', ')}) VALUES (${columns.map(() => '?').join(', ')}) `
        + `ON DUPLICATE KEY UPDATE ${columns.filter((c) => c.endsWith('_id') === false).map((c) => `\`${c}\` = VALUES(\`${c}\`)`).join(', ')}`;
      const [result] = await conn.execute(sql, values.map((v) => v === undefined ? null : v));
      await conn.execute(
        'INSERT INTO migration_id_map (source_system, source_table, source_id, target_table, target_id, tenant_id, project_id) '
        + 'VALUES (?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE source_id = source_id',
        [SOURCE_SYSTEM, SOURCE_TABLE[table], id.sourceId, table, id.targetId, args.tenant, projectId]
      );
      stats[SOURCE_TABLE[table]].upserted++;
      return result.affectedRows;
    };

    for (const item of projectRows) {
      const p = item.source;
      const deletedAt = p.status && p.status !== 'active' ? formatDateTime(p.updated_at) : null;
      await put('bid_project', { sourceId: p.id, targetId: item.targetId }, item.targetId, [
        'project_id', 'tenant_id', 'name', 'code', 'buyer', 'bidder_role', 'deadline', 'stage', 'note', 'created_at', 'deleted_at'
      ], [
        item.targetId, args.tenant, p.name, p.code, p.buyer, 'BIDDER', null, item.stage,
        truncate(p.note, 1000, warnings, `project ${p.id} note`), formatDateTime(p.created_at), deletedAt
      ]);
    }

    for (const d of documents) {
      const targetId = documentMap.get(d.id);
      const projectId = projectMap.get(d.project_id);
      const st = documentStatus(d.status, warnings, d.id);
      const ext = extensionOf(d.stored_name || d.name);
      const key = `${args.tenant}/${projectId}/_incoming/${targetId}${ext}`;
      const version = `V${Number.isFinite(Number(d.version)) ? Number(d.version) : 1}.0`;
      await put('bid_document', { sourceId: d.id, targetId }, projectId, [
        'document_id', 'tenant_id', 'project_id', 'filename', 'kind', 'subject', 'version', 'page_count',
        'content_hash', 'status', 'parse_status', 'storage_key', 'created_by', 'size_bytes', 'content_type',
        'etag', 'uploaded_at', 'task_id', 'runtime_file_id', 'failure_reason', 'created_at'
      ], [
        targetId, args.tenant, projectId, truncate(d.name, 255, warnings, `document ${d.id} name`), d.kind,
        truncate(d.subject, 255, warnings, `document ${d.id} subject`), version, d.page_count || 0,
        d.sha256 || sha256(fs.readFileSync(path.join(sourceFiles, d.stored_name))), st.status, st.parseStatus,
        key, null, d.size_bytes, contentTypeOf(d), null, formatDateTime(d.created_at || d.updated_at),
        null, null, truncate(d.error, 255, warnings, `document ${d.id} error`), formatDateTime(d.created_at)
      ]);
    }

    for (const b of blocks) {
      const targetId = idFor('block', b.id);
      const documentId = documentMap.get(b.document_id);
      const projectId = projectMap.get(b.project_id);
      let cells = null;
      if (b.cells != null && String(b.cells).trim() !== '') {
        try {
          cells = JSON.stringify(JSON.parse(b.cells));
        } catch {
          warnings.add(`block ${b.id} cells 非合法 JSON，置空`);
        }
      }
      await put('bid_block', { sourceId: b.id, targetId }, projectId, [
        'block_id', 'tenant_id', 'project_id', 'document_id', 'seq', 'kind', 'style', 'level',
        'chapter', 'section', 'page', 'table_index', 'row_index', 'text', 'char_count', 'cells',
        'locator', 'source_hash', 'created_at'
      ], [
        targetId, args.tenant, projectId, documentId, b.seq, b.kind,
        truncate(b.style, 64, warnings, `block ${b.id} style`), b.level,
        truncate(b.chapter, 255, warnings, `block ${b.id} chapter`),
        truncate(b.section, 255, warnings, `block ${b.id} section`),
        b.page, b.table_index, b.row_index, b.text, b.char_count ?? String(b.text || '').length,
        cells, truncate(b.locator, 512, warnings, `block ${b.id} locator`), b.source_hash,
        formatDateTime(b.created_at)
      ]);
    }

    for (const c of clauses) {
      const targetId = idFor('clause', c.id);
      const documentId = documentMap.get(c.document_id);
      const projectId = projectMap.get(c.project_id);
      await put('bid_clause', { sourceId: c.id, targetId }, projectId, [
        'clause_id', 'tenant_id', 'project_id', 'document_id', 'category', 'theme', 'code', 'title', 'body',
        'chapter', 'section', 'page', 'locator', 'source_hash', 'keywords', 'theme_rule', 'enabled', 'seq',
        'method', 'rule_ref', 'indexed_at', 'created_at', 'updated_at'
      ], [
        targetId, args.tenant, projectId, documentId, c.category, c.theme, c.code,
        truncate(c.title, 255, warnings, `clause ${c.id} title`), c.body,
        truncate(c.chapter, 255, warnings, `clause ${c.id} chapter`),
        truncate(c.section, 255, warnings, `clause ${c.id} section`),
        c.page, truncate(c.locator, 512, warnings, `clause ${c.id} locator`), c.source_hash,
        truncate(c.keywords, 512, warnings, `clause ${c.id} keywords`),
        truncate(c.theme_rule, 512, warnings, `clause ${c.id} theme_rule`),
        c.enabled == null ? 1 : c.enabled, c.seq, c.method || 'rule',
        truncate(c.rule_ref, 512, warnings, `clause ${c.id} rule_ref`),
        formatDateTime(c.indexed_at), formatDateTime(c.created_at), formatDateTime(c.created_at)
      ]);
    }

    for (const f of findings) {
      const targetId = idFor('finding', f.id);
      const projectId = projectMap.get(f.project_id);
      const documentId = f.document_id ? documentMap.get(f.document_id) : null;
      const clauseId = f.clause_id ? idFor('clause', f.clause_id) : null;
      const reviewed = f.status && f.status !== 'open';
      const confidence = Number.isFinite(Number(f.confidence))
        ? Math.min(1, Math.max(0, Math.round(Number(f.confidence) * 1000) / 1000))
        : null;
      await put('bid_finding', { sourceId: f.id, targetId }, projectId, [
        'finding_id', 'tenant_id', 'project_id', 'document_id', 'clause_id', 'check_code', 'subject',
        'verdict', 'level', 'confidence', 'evidence', 'method', 'rule_ref', 'limitation', 'source_hash',
        'chain_id', 'reviewer', 'review_note', 'reviewed_at', 'status', 'created_at', 'updated_at'
      ], [
        targetId, args.tenant, projectId, documentId, clauseId, f.check_code,
        truncate(f.subject, 255, warnings, `finding ${f.id} subject`), f.verdict,
        truncate(f.level, 8, warnings, `finding ${f.id} level`), confidence, f.evidence,
        truncate(f.method, 512, warnings, `finding ${f.id} method`),
        truncate(f.rule_ref, 512, warnings, `finding ${f.id} rule_ref`),
        truncate(f.limitation, 1024, warnings, `finding ${f.id} limitation`), f.source_hash,
        truncate(f.chain_id, 64, warnings, `finding ${f.id} chain_id`),
        truncate(f.reviewer, 100, warnings, `finding ${f.id} reviewer`),
        truncate(f.review_note, 2000, warnings, `finding ${f.id} review_note`),
        reviewed ? formatDateTime(f.updated_at) : null, f.status || 'open',
        formatDateTime(f.created_at), formatDateTime(f.updated_at)
      ]);
    }

    for (const a of artifacts) {
      const targetId = artifactMap.get(a.id);
      const projectId = projectMap.get(a.project_id);
      const ext = extensionOf(a.stored_name || a.name);
      const key = `${args.tenant}/${projectId}/artifacts/${targetId}${ext}`;
      await put('bid_artifact', { sourceId: a.id, targetId }, projectId, [
        'artifact_id', 'tenant_id', 'project_id', 'kind', 'name', 'storage_key', 'sha256',
        'size_bytes', 'summary', 'created_by', 'created_at'
      ], [
        targetId, args.tenant, projectId, a.kind, truncate(a.name, 255, warnings, `artifact ${a.id} name`),
        key, a.sha256, a.size_bytes, truncate(a.summary, 512, warnings, `artifact ${a.id} summary`),
        null, formatDateTime(a.created_at)
      ]);
    }

    await conn.commit();
    report.database = stats;
    console.log('数据库写入完成：' + Object.entries(stats).map(([k, v]) => `${k}=${v.upserted}`).join('，'));

    // 3) 校验：行数、定位回查、产物下载
    console.log('执行迁移校验 …');
    const targetProjectIds = [...new Set(projectMap.values())];
    const inProjects = targetProjectIds.map(() => '?').join(',');
    const countTarget = async (table) => {
      const [rows] = await conn.query(
        `SELECT COUNT(*) AS c FROM ${table} WHERE tenant_id = ? AND project_id IN (${inProjects})`,
        [args.tenant, ...targetProjectIds]
      );
      return Number(rows[0].c);
    };
    const rowCounts = {
      project: targetProjectIds.length,
      document: await countTarget('bid_document'),
      block: await countTarget('bid_block'),
      clause: await countTarget('bid_clause'),
      finding: await countTarget('bid_finding'),
      artifact: await countTarget('bid_artifact')
    };
    const countOk = Object.keys(rowCounts).every((k) => rowCounts[k] === report.sourceCounts[k]);

    const locatorSamples = [];
    for (const d of documents) {
      const samples = all(
        `SELECT id, kind, locator, source_hash, text, table_index, row_index
           FROM block WHERE document_id = ? AND locator IS NOT NULL
          ORDER BY CASE WHEN kind = 'table_row' THEN 0 ELSE 1 END, seq LIMIT 2`,
        d.id
      );
      for (const s of samples) {
        const targetId = mapping.get(`block|${s.id}`).target_id;
        const [rows] = await conn.query(
          'SELECT locator, source_hash, `text`, table_index, row_index FROM bid_block WHERE block_id = ?',
          [targetId]
        );
        const hit = rows[0];
        locatorSamples.push({
          sourceBlockId: s.id, targetBlockId: targetId, documentId: d.id,
          locator: s.locator,
          ok: Boolean(hit) && hit.locator === s.locator && hit.source_hash === s.source_hash
            && hit.text === s.text && hit.table_index === s.table_index && hit.row_index === s.row_index
        });
      }
    }

    const fieldSamples = [];
    const checkFields = async (table, pk, sourceId, targetId, expected) => {
      const [rows] = await conn.query(`SELECT * FROM ${table} WHERE ${pk} = ?`, [targetId]);
      const row = rows[0];
      const mismatches = [];
      for (const [field, want] of Object.entries(expected)) {
        const got = row ? row[field] : undefined;
        const ok = want === null
          ? got === null
          : typeof want === 'number' ? Number(got) === want : String(got) === String(want);
        if (!ok) mismatches.push({ field, expected: want, actual: got ?? null });
      }
      fieldSamples.push({ table, sourceId, targetId, ok: Boolean(row) && mismatches.length === 0, mismatches });
    };
    for (const item of projectRows) {
      const p = item.source;
      await checkFields('bid_project', 'project_id', p.id, item.targetId, {
        name: p.name, code: p.code, buyer: p.buyer, stage: item.stage,
        note: truncate(p.note, 1000, warnings, `project ${p.id} note`)
      });
    }
    for (const d of documents) {
      const st = documentStatus(d.status, warnings, d.id);
      await checkFields('bid_document', 'document_id', d.id, documentMap.get(d.id), {
        filename: truncate(d.name, 255, warnings, `document ${d.id} name`), kind: d.kind,
        version: `V${Number.isFinite(Number(d.version)) ? Number(d.version) : 1}.0`,
        page_count: d.page_count || 0, content_hash: d.sha256, status: st.status, parse_status: st.parseStatus,
        size_bytes: d.size_bytes
      });
    }
    for (const p of projects) {
      const rows = clauses.filter((c) => c.project_id === p.id);
      const picks = [...new Set([0, Math.floor(rows.length / 2), rows.length - 1])]
        .filter((i) => i >= 0 && i < rows.length).map((i) => rows[i]);
      for (const c of picks) {
        await checkFields('bid_clause', 'clause_id', c.id, mapping.get(`clause|${c.id}`).target_id, {
          category: c.category, code: c.code, title: truncate(c.title, 255, warnings, `clause ${c.id} title`),
          body: c.body, source_hash: c.source_hash, enabled: c.enabled == null ? 1 : c.enabled,
          method: c.method || 'rule'
        });
      }
    }
    for (const p of projects) {
      const rows = findings.filter((f) => f.project_id === p.id);
      const picks = [...new Set([0, Math.floor(rows.length / 2), rows.length - 1])]
        .filter((i) => i >= 0 && i < rows.length).map((i) => rows[i]);
      for (const f of picks) {
        const confidence = Number.isFinite(Number(f.confidence))
          ? Math.min(1, Math.max(0, Math.round(Number(f.confidence) * 1000) / 1000))
          : null;
        await checkFields('bid_finding', 'finding_id', f.id, mapping.get(`finding|${f.id}`).target_id, {
          check_code: f.check_code, verdict: f.verdict, level: truncate(f.level, 8, warnings, `finding ${f.id} level`),
          confidence, status: f.status || 'open'
        });
      }
    }
    for (const a of artifacts) {
      await checkFields('bid_artifact', 'artifact_id', a.id, artifactMap.get(a.id), {
        kind: a.kind, name: truncate(a.name, 255, warnings, `artifact ${a.id} name`),
        sha256: a.sha256, size_bytes: a.size_bytes
      });
    }

    const artifactDownloads = [];
    for (const a of artifacts) {
      const targetId = artifactMap.get(a.id);
      const [rows] = await conn.query(
        'SELECT storage_key, sha256, size_bytes FROM bid_artifact WHERE artifact_id = ?', [targetId]);
      const hit = rows[0];
      const body = await s3.get(hit.storage_key);
      const digest = sha256(body);
      artifactDownloads.push({
        sourceId: a.id, targetId, artifactId: targetId, sizeBytes: body.length,
        sha256: digest, ok: digest === hit.sha256 && body.length === Number(hit.size_bytes)
      });
    }

    const documentDownloads = [];
    for (const d of documents) {
      const targetId = documentMap.get(d.id);
      const [rows] = await conn.query(
        'SELECT storage_key, content_hash FROM bid_document WHERE document_id = ?', [targetId]);
      const hit = rows[0];
      const body = await s3.get(hit.storage_key);
      documentDownloads.push({
        sourceId: d.id, documentId: targetId, sizeBytes: body.length,
        ok: sha256(body) === hit.content_hash
      });
    }

    report.validation = {
      rowCounts: { source: report.sourceCounts, target: rowCounts, ok: countOk },
      locatorSamples,
      locatorOk: locatorSamples.filter((s) => s.ok).length,
      locatorTotal: locatorSamples.length,
      fieldSamples,
      fieldSamplesOk: fieldSamples.every((s) => s.ok),
      artifactDownloads,
      artifactDownloadsOk: artifactDownloads.every((a) => a.ok),
      documentDownloads,
      documentDownloadsOk: documentDownloads.every((d) => d.ok)
    };
    report.mappings = [...mapping.values()]
      .filter((m) => m.source_table === 'project')
      .map((m) => ({
        sourceTable: m.source_table, sourceId: m.source_id, targetTable: m.target_table,
        targetId: m.target_id
      }));
    report.mappingCount = mapping.size;
    report.mappingCounts = [...mapping.values()].reduce((acc, m) => {
      acc[m.source_table] = (acc[m.source_table] || 0) + 1;
      return acc;
    }, {});
    report.warnings = [...warnings];
    report.durationMs = Date.now() - startedAt;
    writeReport(args.report, report);

    const failures = [];
    if (!countOk) failures.push('行数不一致');
    if (documents.length > 0 && locatorSamples.length === 0) failures.push('定位回查样本为空');
    if (locatorSamples.some((s) => !s.ok)) failures.push('定位回查失败');
    if (fieldSamples.some((s) => !s.ok)) failures.push(`字段抽样不一致 ${fieldSamples.filter((s) => !s.ok).length} 条`);
    if (!artifactDownloads.every((a) => a.ok)) failures.push('产物下载校验失败');
    if (!documentDownloads.every((d) => d.ok)) failures.push('文件下载校验失败');
    if (warnings.size) failures.push(`字段告警 ${warnings.size} 条（见报告）`);
    console.log(`报告：${args.report}`);
    console.log(`行数：${JSON.stringify(rowCounts)}；定位回查 ${report.validation.locatorOk}/${locatorSamples.length}；字段抽样 ${fieldSamples.filter((s) => s.ok).length}/${fieldSamples.length}；产物下载 ${artifactDownloads.filter((a) => a.ok).length}/${artifactDownloads.length}；文件下载 ${documentDownloads.filter((d) => d.ok).length}/${documentDownloads.length}`);
    if (failures.length) {
      console.error('迁移校验未全部通过：' + failures.join('；'));
      process.exitCode = 1;
    } else {
      console.log('迁移校验全部通过');
    }
  } catch (error) {
    try { await conn.rollback(); } catch { /* 未开启事务时忽略 */ }
    report.error = error.message;
    report.warnings = [...warnings];
    report.durationMs = Date.now() - startedAt;
    try { writeReport(args.report, report); } catch { /* 报告写入失败不掩盖原始错误 */ }
    throw error;
  } finally {
    db.close();
    await conn.end();
  }
}

function writeReport(file, report) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, JSON.stringify(report, null, 2) + '\n');
}

main().catch((error) => {
  console.error(error.stack || error.message);
  process.exit(1);
});
