/**
 * 文件沙箱（POC 策略层）
 *
 * 约束：
 *  - 只允许访问配置根目录下的“直接子文件”，拒绝绝对路径、`..`、子目录与 NUL；
 *  - 符号链接一律拒绝（含目标在根内的链接），防止根外逃逸；
 *  - 读取/写入均有字节上限；结果写入使用同目录临时文件 + rename 原子替换；
 *  - 任务级 scope 文件登记允许的文件白名单，工具按 sessionId→taskId 读取 scope。
 *
 * 这是策略围栏而非内核隔离：约东 TOCTOU 由“写入前重新 canonicalize/校验”收窄，
 * 不承诺对抗宿主上的恶意并发进程。
 */
import { lstat, mkdir, readFile, realpath, rename, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { randomBytes } from 'node:crypto';

const envInt = (name, fallback) => {
  const n = Number(process.env[name]);
  return Number.isFinite(n) && n > 0 ? n : fallback;
};

export const LIMITS = {
  maxDocumentBytes: envInt('INLOE_MAX_DOCUMENT_BYTES', 10 * 1024 * 1024),
  maxResultBytes: envInt('INLOE_MAX_RESULT_BYTES', 1024 * 1024),
  maxScopeBytes: envInt('INLOE_MAX_SCOPE_BYTES', 64 * 1024),
  maxFileIdsPerTask: envInt('INLOE_MAX_FILE_IDS', 10),
};

export const FILE_ID_PATTERN = /^file_[a-z0-9]{8,32}\.[A-Za-z0-9]{1,8}$/;
export const TASK_ID_PATTERN = /^task_[A-Za-z0-9_-]{4,64}$/;

export function sandboxError(code, message, status = 403) {
  const err = new Error(message);
  err.code = code;
  err.status = status;
  return err;
}

/** 仅用于本地探针/单测：显式开关，生产不得设置 */
export function allowUnscoped() {
  return process.env.INLOE_SANDBOX_ALLOW_UNSCOPED === '1';
}

export function scopeRootDir() {
  return process.env.INLOE_SCOPE_ROOT ?? path.resolve(process.cwd(), 'data/scopes');
}

function assertSafeName(name, code, label) {
  if (typeof name !== 'string' || name.length === 0) {
    throw sandboxError(code, `${label} 必填`);
  }
  if (name.length > 128) {
    throw sandboxError(code, `${label} 过长`);
  }
  if (name.includes('\0')) {
    throw sandboxError(code, `${label} 含非法字符`);
  }
  if (name !== path.basename(name) || name === '.' || name === '..') {
    throw sandboxError(code, `${label} 只能是根目录下的直接文件名：${name}`);
  }
}

async function ensureRoot(root, code = 'SANDBOX_ROOT_INVALID') {
  if (typeof root !== 'string' || !path.isAbsolute(root)) {
    throw sandboxError(code, `沙箱根目录必须是绝对路径：${root}`, 500);
  }
  await mkdir(root, { recursive: true });
  const info = await lstat(root);
  if (!info.isDirectory()) throw sandboxError(code, `沙箱根目录不是目录：${root}`, 500);
  return realpath(root);
}

/** 解析并校验根目录下的直接子路径；不做存在性检查 */
async function childPath(root, name, { nameCode = 'SANDBOX_INVALID_NAME', label = '文件名' } = {}) {
  assertSafeName(name, nameCode, label);
  const rootReal = await ensureRoot(root);
  const candidate = path.resolve(rootReal, name);
  if (path.dirname(candidate) !== rootReal) {
    throw sandboxError('SANDBOX_PATH_ESCAPE', `路径越出沙箱根：${name}`);
  }
  return { rootReal, candidate };
}

/** 校验可读文件：必须是根目录下直接子文件、非符号链接、非目录，且不超过上限 */
export async function statScopedFile(root, name, { maxBytes = LIMITS.maxDocumentBytes, nameCode } = {}) {
  const { candidate } = await childPath(root, name, { nameCode });
  let info;
  try {
    info = await lstat(candidate);
  } catch {
    throw sandboxError('SANDBOX_FILE_NOT_FOUND', `文件不存在：${name}`, 404);
  }
  if (info.isSymbolicLink()) {
    throw sandboxError('SANDBOX_SYMLINK_DENIED', `符号链接不允许访问：${name}`);
  }
  if (!info.isFile()) {
    throw sandboxError('SANDBOX_NOT_REGULAR_FILE', `只允许普通文件：${name}`);
  }
  if (info.size > maxBytes) {
    throw sandboxError('SANDBOX_FILE_TOO_LARGE', `文件超过上限 ${maxBytes} 字节：${name}`, 413);
  }
  const real = await realpath(candidate);
  if (path.dirname(real) !== path.dirname(candidate)) {
    throw sandboxError('SANDBOX_PATH_ESCAPE', `文件真实路径越出沙箱根：${name}`);
  }
  return { path: real, size: info.size };
}

export async function readScopedBuffer(root, name, opts = {}) {
  const { path: file, size } = await statScopedFile(root, name, opts);
  const maxBytes = opts.maxBytes ?? LIMITS.maxDocumentBytes;
  const buffer = await readFile(file);
  if (buffer.byteLength > maxBytes) {
    throw sandboxError('SANDBOX_FILE_TOO_LARGE', `文件读取后超过上限 ${maxBytes} 字节：${name}`, 413);
  }
  return { buffer, size };
}

export async function readScopedText(root, name, opts = {}) {
  const { buffer, size } = await readScopedBuffer(root, name, opts);
  return { text: buffer.toString('utf8'), size };
}

export async function writeScopedJson(root, name, value, { maxBytes = LIMITS.maxResultBytes, nameCode } = {}) {
  const { candidate } = await childPath(root, name, { nameCode, label: '写入文件名' });
  const data = `${JSON.stringify(value, null, 2)}\n`;
  const bytes = Buffer.byteLength(data);
  if (bytes > maxBytes) {
    throw sandboxError('SANDBOX_RESULT_TOO_LARGE', `写入内容超过上限 ${maxBytes} 字节`, 413);
  }
  try {
    const existing = await lstat(candidate);
    if (existing.isSymbolicLink()) throw sandboxError('SANDBOX_SYMLINK_DENIED', `符号链接不允许写入：${name}`);
    if (!existing.isFile()) throw sandboxError('SANDBOX_NOT_REGULAR_FILE', `目标不是普通文件：${name}`);
  } catch (err) {
    if (err.code !== 'ENOENT') throw err;
  }
  const tmp = path.join(path.dirname(candidate), `.${name}.${process.pid}.${randomBytes(4).toString('hex')}.tmp`);
  try {
    await writeFile(tmp, data, { encoding: 'utf8', mode: 0o600, flag: 'wx' });
    await rename(tmp, candidate);
  } catch (err) {
    await rm(tmp, { force: true }).catch(() => {});
    throw err;
  }
  return { path: name, bytes };
}

/** 读取 JSON；文件不存在返回 null（结果文件是轮次结束后才出现的） */
export async function tryReadScopedJson(root, name, { maxBytes = LIMITS.maxResultBytes, nameCode } = {}) {
  try {
    const { text } = await readScopedText(root, name, { maxBytes, nameCode });
    return JSON.parse(text);
  } catch (err) {
    if (err.code === 'SANDBOX_FILE_NOT_FOUND' || err.code === 'ENOENT') return null;
    if (err instanceof SyntaxError) {
      throw sandboxError('SANDBOX_RESULT_INVALID_JSON', `结果文件不是合法 JSON：${name}`, 500);
    }
    throw err;
  }
}

/* ---------------- 任务 scope ---------------- */

function scopeFile(taskId) {
  if (!TASK_ID_PATTERN.test(String(taskId))) {
    throw sandboxError('SANDBOX_INVALID_TASK_ID', `非法任务 ID：${taskId}`, 400);
  }
  return `${taskId}.json`;
}

export function validateScope(scope) {
  if (!scope || typeof scope !== 'object') throw sandboxError('SANDBOX_SCOPE_INVALID', '任务作用域格式非法');
  if (scope.version !== 1) throw sandboxError('SANDBOX_SCOPE_INVALID', '任务作用域版本不支持');
  if (!TASK_ID_PATTERN.test(String(scope.taskId))) throw sandboxError('SANDBOX_SCOPE_INVALID', '任务作用域 taskId 非法');
  if (typeof scope.projectId !== 'string' || !scope.projectId) throw sandboxError('SANDBOX_SCOPE_INVALID', '任务作用域 projectId 缺失');
  if (!Array.isArray(scope.fileIds) || !scope.fileIds.every((f) => FILE_ID_PATTERN.test(f))) {
    throw sandboxError('SANDBOX_SCOPE_INVALID', '任务作用域 fileIds 非法');
  }
  return scope;
}

export async function writeTaskScope(scope, { scopeRoot = scopeRootDir() } = {}) {
  const valid = validateScope({ version: 1, ...scope });
  await writeScopedJson(scopeRoot, scopeFile(valid.taskId), valid, { maxBytes: LIMITS.maxScopeBytes, nameCode: 'SANDBOX_INVALID_TASK_ID' });
  return valid;
}

export async function loadTaskScope(taskId, { scopeRoot = scopeRootDir() } = {}) {
  let scope;
  try {
    scope = await tryReadScopedJson(scopeRoot, scopeFile(taskId), { maxBytes: LIMITS.maxScopeBytes, nameCode: 'SANDBOX_INVALID_TASK_ID' });
  } catch (err) {
    if (err.code === 'SANDBOX_FILE_NOT_FOUND' || err.code === 'ENOENT') scope = null;
    else throw err;
  }
  if (!scope) throw sandboxError('SANDBOX_SCOPE_MISSING', `任务作用域未建立：${taskId}`, 403);
  const valid = validateScope(scope);
  if (valid.taskId !== taskId) throw sandboxError('SANDBOX_SCOPE_MISMATCH', '任务作用域与会话不一致', 403);
  return valid;
}

export function assertScopeProject(scope, projectId) {
  if (scope.projectId !== projectId) {
    throw sandboxError('PROJECT_MISMATCH', `任务上下文与查询项目不一致：${projectId}`, 403);
  }
}

export function assertScopeFile(scope, fileId) {
  if (!scope.fileIds.includes(fileId)) {
    throw sandboxError('SANDBOX_FILE_NOT_ALLOWED', `文件不在当前任务白名单：${fileId}`, 403);
  }
}

export function assertScopeTask(scope, taskId) {
  if (scope.taskId !== taskId) {
    throw sandboxError('SANDBOX_TASK_MISMATCH', `结果任务 ID 与当前会话不一致：${taskId}`, 403);
  }
}

/** 工具入口统一取 scope：有 ctx.scope 用之；否则显式探针开关放行；两者皆无则拒绝 */
export function requireScope(ctx = {}) {
  if (ctx.scope) return ctx.scope;
  if (allowUnscoped()) return null;
  throw sandboxError('SANDBOX_SCOPE_MISSING', '任务作用域未建立，工具拒绝执行', 403);
}

export async function statUploadedFile(storageRoot, fileId, opts = {}) {
  if (typeof fileId !== 'string' || !FILE_ID_PATTERN.test(fileId)) {
    throw sandboxError('SANDBOX_INVALID_FILE_ID', `非法文件 ID：${fileId}`, 400);
  }
  return statScopedFile(storageRoot, fileId, { ...opts, nameCode: 'SANDBOX_INVALID_FILE_ID' });
}

export async function fileSizeOf(root, name) {
  const { size } = await statScopedFile(root, name);
  return size;
}
