/**
 * 任务文件作用域：建任务时校验文件并落 scope 文件，供 DSH 插件按会话取用。
 * 校验在入队前完成，避免产生“已创建但文件越界”的孤儿任务。
 */
import {
  LIMITS,
  loadTaskScope,
  statUploadedFile,
  tryReadScopedJson,
  writeScopedJson,
  writeTaskScope,
} from '../../plugins/inloe-demo-plugin/src/sandbox.mjs';
import { GatewayError } from './errors.mjs';

const OWNER_MAX_BYTES = 8 * 1024;

function ownerFileName(fileId) {
  return `${fileId}.owner.json`;
}

/** 上传时登记文件归属，落盘后建任务才能跨进程/重启校验 */
export async function writeFileOwner({ ownersRoot, fileId, tenantId, filename, size, hash }) {
  const owner = {
    version: 1,
    fileId,
    tenantId,
    filename,
    size,
    hash,
    createdAt: new Date().toISOString(),
  };
  try {
    await writeScopedJson(ownersRoot, ownerFileName(fileId), owner, {
      maxBytes: OWNER_MAX_BYTES,
      nameCode: 'SANDBOX_INVALID_FILE_ID',
    });
  } catch (err) {
    throw new GatewayError('GW_FILE_OWNER_WRITE_FAILED', 500, `文件归属写入失败：${err.message}`);
  }
  return owner;
}

async function readFileOwner(ownersRoot, fileId) {
  try {
    const owner = await tryReadScopedJson(ownersRoot, ownerFileName(fileId), {
      maxBytes: OWNER_MAX_BYTES,
      nameCode: 'SANDBOX_INVALID_FILE_ID',
    });
    if (!owner || owner.version !== 1 || owner.fileId !== fileId || typeof owner.tenantId !== 'string' || !owner.tenantId) {
      return null;
    }
    return owner;
  } catch {
    // 元数据损坏/缺失一律按无权访问处理（fail closed）
    return null;
  }
}

export async function validateTaskFiles({ storageRoot, ownersRoot, fileIds, tenantId }) {
  const list = fileIds ?? [];
  if (!Array.isArray(list)) {
    throw new GatewayError('GW_FILE_OUT_OF_SCOPE', 400, 'input.fileIds 必须是数组');
  }
  if (list.length > LIMITS.maxFileIdsPerTask) {
    throw new GatewayError('GW_FILE_OUT_OF_SCOPE', 400, `单任务文件数超过上限 ${LIMITS.maxFileIdsPerTask}`);
  }
  const unique = [...new Set(list)];
  for (const fileId of unique) {
    try {
      await statUploadedFile(storageRoot, fileId, { maxBytes: LIMITS.maxDocumentBytes });
    } catch (err) {
      const status = err.status === 404 ? 404 : 400;
      throw new GatewayError(err.code ?? 'GW_FILE_OUT_OF_SCOPE', status, `文件不在可访问范围：${err.message}`);
    }
    const owner = await readFileOwner(ownersRoot, fileId);
    if (!owner || owner.tenantId !== tenantId) {
      throw new GatewayError('GW_FILE_FORBIDDEN', 403, `文件不属于调用方租户：${fileId}`);
    }
  }
  return unique;
}

export async function writeScopeForTask({ task, fileIds, scopeRoot }) {
  const scope = {
    version: 1,
    taskId: task.taskId,
    tenantId: task.tenantId,
    projectId: task.projectId,
    fileIds,
    approvalRequired: task.approvalRequired === true,
    createdAt: new Date().toISOString(),
  };
  try {
    await writeTaskScope(scope, { scopeRoot });
  } catch (err) {
    throw new GatewayError('GW_SCOPE_WRITE_FAILED', 500, `任务作用域写入失败：${err.message}`);
  }
  return scope;
}

export async function loadScopeForTask(taskId, scopeRoot) {
  try {
    return await loadTaskScope(taskId, { scopeRoot });
  } catch {
    return null;
  }
}
