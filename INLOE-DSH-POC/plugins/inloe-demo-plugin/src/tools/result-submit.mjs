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

// 模型工具参数改用字符串：上游网关对长嵌套对象工具参数不流式输出，超过空闲阈值会断流；
// JSON 字符串按 token 流式返回，这里兼容对象与字符串两种入参。
export function parseResultArg(result) {
  if (typeof result !== 'string') return result;
  let text = result.trim();
  const fenced = text.match(/^```(?:json)?\s*([\s\S]*?)\s*```$/i);
  if (fenced) text = fenced[1].trim();
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch (err) {
    const bad = new Error(`result 必须是合法 JSON 字符串：${err.message}`);
    bad.code = 'INVALID_ARGUMENT';
    bad.status = 400;
    throw bad;
  }
  if (typeof parsed === 'string') {
    try {
      parsed = JSON.parse(parsed);
    } catch {
      /* 保留单层字符串，由上层信封校验给出明确错误 */
    }
  }
  return parsed;
}

export async function submitResult({ taskId, result }, ctx = {}) {
  const normalized = parseResultArg(result);
  if (!taskId || !normalized) {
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

  const stored = await writeScopedJson(RESULT_ROOT, `${taskId}.json`, normalized, {
    maxBytes: LIMITS.maxResultBytes,
  });
  return { stored: true, path: stored.path, bytes: stored.bytes };
}

export default { submitResult };
