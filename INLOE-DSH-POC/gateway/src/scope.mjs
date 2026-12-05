/**
 * 任务文件作用域：建任务时校验文件并落 scope 文件，供 DSH 插件按会话取用。
 * 校验在入队前完成，避免产生“已创建但文件越界”的孤儿任务。
 */
import { LIMITS, loadTaskScope, statUploadedFile, writeTaskScope } from '../../plugins/inloe-demo-plugin/src/sandbox.mjs';
import { GatewayError } from './tasks.mjs';

export async function validateTaskFiles({ storageRoot, fileIds }) {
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
