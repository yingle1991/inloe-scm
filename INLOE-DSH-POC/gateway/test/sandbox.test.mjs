/**
 * 文件沙箱策略测试：路径围栏、符号链接、大小上限、任务 scope 白名单。
 * 通过临时目录隔离，不触碰仓库 data 目录。
 */
import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, readFile, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';

const ROOT = await mkdtemp(path.join(tmpdir(), 'inloe-sandbox-'));
const FILES = path.join(ROOT, 'files');
const RESULTS = path.join(ROOT, 'results');
const SCOPES = path.join(ROOT, 'scopes');

process.env.INLOE_STORAGE_ROOT = FILES;
process.env.INLOE_RESULT_ROOT = RESULTS;
process.env.INLOE_SCOPE_ROOT = SCOPES;
process.env.INLOE_MAX_DOCUMENT_BYTES = '1024';
process.env.INLOE_MAX_RESULT_BYTES = '1024';
delete process.env.INLOE_SANDBOX_ALLOW_UNSCOPED;

const { parseDocument } = await import('../../plugins/inloe-demo-plugin/src/tools/parse-document.mjs');
const { submitResult } = await import('../../plugins/inloe-demo-plugin/src/tools/result-submit.mjs');
const { queryProject } = await import('../../plugins/inloe-demo-plugin/src/tools/project-query.mjs');
const { loadTaskScope, statScopedFile, writeTaskScope } = await import(
  '../../plugins/inloe-demo-plugin/src/sandbox.mjs'
);

const TASK = 'task_sandbox1';
const FILE = 'file_aaaaaaaaaaaa.txt';
const FIXTURE = `第二章 资格要求\n2.1 需具备一级资质。\n\f第三章 评标办法\n3.1 技术标采用暗标。`;

async function scopeWith(over = {}) {
  const scope = {
    version: 1,
    taskId: TASK,
    tenantId: 'tenant_001',
    projectId: 'project_001',
    fileIds: [FILE],
    approvalRequired: true,
    createdAt: new Date().toISOString(),
    ...over,
  };
  await writeTaskScope(scope, { scopeRoot: SCOPES });
  return loadTaskScope(scope.taskId, { scopeRoot: SCOPES });
}

before(async () => {
  await mkdir(FILES, { recursive: true });
  await mkdir(RESULTS, { recursive: true });
  await writeFile(path.join(FILES, FILE), FIXTURE, 'utf8');
});

after(async () => {
  await rm(ROOT, { recursive: true, force: true });
});

test('scope：缺失时工具拒绝执行', async () => {
  await assert.rejects(queryProject({ projectId: 'project_001' }, { scope: null }), (err) => err.code === 'SANDBOX_SCOPE_MISSING');
  await assert.rejects(loadTaskScope('task_missing1', { scopeRoot: SCOPES }), (err) => err.code === 'SANDBOX_SCOPE_MISSING');
});

test('scope：项目/租户不匹配被拒', async () => {
  const scope = await scopeWith();
  await assert.rejects(queryProject({ projectId: 'project_002' }, { scope }), (err) => err.code === 'PROJECT_MISMATCH');
  const foreign = await scopeWith({ tenantId: 'tenant_999' });
  await assert.rejects(queryProject({ projectId: 'project_001' }, { scope: foreign }), (err) => err.code === 'SANDBOX_TENANT_MISMATCH');
});

test('读取：白名单内文件可解析', async () => {
  const scope = await scopeWith();
  const parsed = await parseDocument({ fileId: FILE, projectId: 'project_001' }, { scope });
  assert.equal(parsed.documentId, FILE);
  assert.equal(parsed.pageCount, 2);
  assert.ok(parsed.hash);
});

test('读取：`..` 与绝对路径被拒', async () => {
  const scope = await scopeWith();
  for (const bad of ['../secret.txt', '/etc/passwd', 'sub/file.txt', '..\\secret.txt']) {
    await assert.rejects(parseDocument({ fileId: bad, projectId: 'project_001' }, { scope }), (err) => err.code === 'SANDBOX_INVALID_FILE_ID');
  }
});

test('读取：白名单外文件被拒', async () => {
  const other = 'file_bbbbbbbbbbbb.txt';
  await writeFile(path.join(FILES, other), 'secret', 'utf8');
  const scope = await scopeWith();
  await assert.rejects(parseDocument({ fileId: other, projectId: 'project_001' }, { scope }), (err) => err.code === 'SANDBOX_FILE_NOT_ALLOWED');
});

test('读取：符号链接被拒', async () => {
  const link = 'file_cccccccccccc.txt';
  const outside = path.join(ROOT, 'outside.txt');
  await writeFile(outside, 'outside secret', 'utf8');
  await symlink(outside, path.join(FILES, link));
  const scope = await scopeWith({ fileIds: [link] });
  await assert.rejects(parseDocument({ fileId: link, projectId: 'project_001' }, { scope }), (err) => err.code === 'SANDBOX_SYMLINK_DENIED');
});

test('读取：超过大小上限被拒', async () => {
  const big = 'file_dddddddddddd.txt';
  await writeFile(path.join(FILES, big), 'x'.repeat(2048), 'utf8');
  const scope = await scopeWith({ fileIds: [big] });
  await assert.rejects(parseDocument({ fileId: big, projectId: 'project_001' }, { scope }), (err) => err.code === 'SANDBOX_FILE_TOO_LARGE');
});

test('写入：未审批拒绝', async () => {
  const scope = await scopeWith();
  await assert.rejects(submitResult({ taskId: TASK, result: { status: 'succeeded' } }, { scope }), (err) => err.code === 'APPROVAL_REQUIRED');
});

test('写入：任务 ID 与 scope 不一致被拒', async () => {
  const scope = await scopeWith();
  await assert.rejects(
    submitResult({ taskId: 'task_other123', result: { status: 'succeeded' } }, { scope, approvalResolved: true }),
    (err) => err.code === 'SANDBOX_TASK_MISMATCH',
  );
});

test('写入：结果落在结果目录且可读回', async () => {
  const scope = await scopeWith();
  const out = await submitResult({ taskId: TASK, result: { status: 'succeeded', clauses: [] } }, { scope, approvalResolved: true });
  assert.equal(out.path, `${TASK}.json`);
  const written = JSON.parse(await readFile(path.join(RESULTS, `${TASK}.json`), 'utf8'));
  assert.equal(written.status, 'succeeded');
});

test('写入：字符串 JSON 结果自动解析并落库', async () => {
  const taskId = 'task_string123';
  const strScope = await scopeWith({ taskId });
  const out = await submitResult(
    { taskId, result: '```json\n{"status":"ok","data":{"summary":"完成"}}\n```' },
    { scope: strScope, approvalResolved: true },
  );
  assert.equal(out.path, `${taskId}.json`);
  const written = JSON.parse(await readFile(path.join(RESULTS, `${taskId}.json`), 'utf8'));
  assert.equal(written.status, 'ok');
  await assert.rejects(
    submitResult({ taskId, result: '{not-json' }, { scope: strScope, approvalResolved: true }),
    (err) => err.code === 'INVALID_ARGUMENT',
  );
});

test('写入：非法任务 ID 被拒（防目录穿越）', async () => {
  const scope = await scopeWith();
  for (const bad of ['../evil', 'task_/../x', 'probe_123']) {
    await assert.rejects(
      submitResult({ taskId: bad, result: { status: 'succeeded' } }, { scope, approvalResolved: true }),
      (err) => err.code === 'SANDBOX_INVALID_TASK_ID',
    );
  }
});

test('写入：符号链接目标被拒', async () => {
  const taskId = 'task_link123';
  const scope = await scopeWith({ taskId });
  const outside = path.join(ROOT, 'evil.json');
  await writeFile(outside, '{}', 'utf8');
  await symlink(outside, path.join(RESULTS, `${taskId}.json`));
  await assert.rejects(
    submitResult({ taskId, result: { status: 'succeeded' } }, { scope, approvalResolved: true }),
    (err) => err.code === 'SANDBOX_SYMLINK_DENIED',
  );
});

test('写入：结果超过上限被拒', async () => {
  const scope = await scopeWith();
  await assert.rejects(
    submitResult({ taskId: TASK, result: { status: 'succeeded', summary: 'x'.repeat(2000) } }, { scope, approvalResolved: true }),
    (err) => err.code === 'SANDBOX_RESULT_TOO_LARGE',
  );
});

test('路径围栏：子目录与根外路径被拒', async () => {
  await mkdir(path.join(FILES, 'sub'), { recursive: true });
  await writeFile(path.join(FILES, 'sub', 'inner.txt'), 'x', 'utf8');
  await assert.rejects(statScopedFile(FILES, 'sub/inner.txt'), (err) => err.code === 'SANDBOX_INVALID_NAME');
  await assert.rejects(statScopedFile(FILES, '../files/' + FILE), (err) => err.code === 'SANDBOX_INVALID_NAME');
});
