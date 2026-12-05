/**
 * inloe_result_submit（T3 业务写入）
 * 语义：只有审批通过后的一次性回传才允许落库，顺序由网关控制。
 *
 * 文件沙箱：结果只能写入结果根目录下的 `<taskId>.json` 直接子文件；
 * 任务 ID 必须与当前会话 scope 一致；内容上限与原子写由 sandbox 模块保证。
 */
import path from 'node:path';
import { LIMITS, TASK_ID_PATTERN, assertScopeTask, requireScope, sandboxError, writeScopedJson } from '../sandbox.mjs';

const RESULT_ROOT = process.env.INLOE_RESULT_ROOT ?? path.resolve(process.cwd(), 'data/results');

export async function submitResult({ taskId, result }, ctx = {}) {
  if (!taskId || !result) {
    const err = new Error('taskId 与 result 必填');
    err.code = 'INVALID_ARGUMENT';
    err.status = 400;
    throw err;
  }
  if (!TASK_ID_PATTERN.test(String(taskId))) {
    throw sandboxError('SANDBOX_INVALID_TASK_ID', `非法任务 ID：${taskId}`, 400);
  }
  if (ctx.approvalResolved !== true) {
    const err = new Error('T3 工具需审批通过后调用');
    err.code = 'APPROVAL_REQUIRED';
    err.status = 409;
    throw err;
  }
  const scope = requireScope(ctx);
  if (scope) assertScopeTask(scope, taskId);

  const stored = await writeScopedJson(RESULT_ROOT, `${taskId}.json`, result, {
    maxBytes: LIMITS.maxResultBytes,
  });
  return { stored: true, path: stored.path, bytes: stored.bytes };
}

export default { submitResult };
