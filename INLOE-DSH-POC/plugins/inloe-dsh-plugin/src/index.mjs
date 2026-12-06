/**
 * inloe-tools：把 INLOE 招投标工具注册进 DSH 插件树。
 * 工具实现复用 plugins/inloe-demo-plugin 的 handler，保证 mock / 进程内 / 插件树三条路径行为一致。
 * inloe_result_submit 为 T3 写操作，执行前通过 approval 服务向 SDK 客户端发起审批。
 */
import { createRequire } from 'node:module'
import { queryProject } from '../../inloe-demo-plugin/src/tools/project-query.mjs'
import { parseDocument } from '../../inloe-demo-plugin/src/tools/parse-document.mjs'
import { submitResult } from '../../inloe-demo-plugin/src/tools/result-submit.mjs'
import { TASK_ID_PATTERN, loadTaskScope } from '../../inloe-demo-plugin/src/sandbox.mjs'

// 插件部署在 DSH 安装目录之外，裸导入无法解析；以 DSH 入口为基准解析依赖。
const dshRequire = createRequire(
  process.env.DSH_BIN
    ?? new URL('../../../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js', import.meta.url),
)
const { defineTool } = await import(dshRequire.resolve('@deepseek-ai/dsh-tools'))

export const name = 'inloe-tools'
export const inject = ['tools']

// 每任务工具调用配额：DSH 插件树内的调用不经过网关 ctx.tool，需在本层独立计数
const MAX_TOOL_CALLS = Number(process.env.INLOE_MAX_TOOL_CALLS_PER_TASK) > 0
  ? Number(process.env.INLOE_MAX_TOOL_CALLS_PER_TASK)
  : 16
const toolCalls = new WeakMap()

function chargeToolCall(exec) {
  const session = exec?.agent?.session
  if (!session) return
  const used = (toolCalls.get(session) ?? 0) + 1
  toolCalls.set(session, used)
  if (used > MAX_TOOL_CALLS) {
    const err = new Error(`任务工具调用超过上限 ${MAX_TOOL_CALLS}`)
    err.code = 'GW_TOOL_QUOTA_EXCEEDED'
    throw err
  }
}

// 网关约定 sessionId = sess_<taskId>；任务 scope 由网关在建任务时写入文件
function taskIdOf(exec) {
  const sessionId = exec?.agent?.session?.id
  if (!sessionId) return null
  const taskId = String(sessionId).replace(/^sess_/, '')
  return TASK_ID_PATTERN.test(taskId) ? taskId : null
}

async function scopeOf(exec) {
  const taskId = taskIdOf(exec)
  return taskId ? loadTaskScope(taskId) : null
}

export function apply(ctx) {
  ctx.tools.register(defineTool({
    name: 'inloe_project_query',
    description: '查询 INLOE 招投标项目基础信息（名称、投标角色、截止时间、阶段）。只读，用于确认任务上下文。',
    parameters: {
      projectId: { type: 'string', required: true, description: '项目 ID，如 project_001' },
    },
    output: {
      schema: { type: 'json' },
      render: (_args, value) => [{ type: 'text', text: JSON.stringify(value) }],
    },
    async execute(args, exec) {
      chargeToolCall(exec)
      return queryProject({ projectId: args.projectId }, { scope: await scopeOf(exec) })
    },
  }))

  ctx.tools.register(defineTool({
    name: 'inloe_document_parse',
    description: '解析 INLOE 招标文件，返回带页码与条款号的结构化文本块（证据可定位）。只读。',
    parameters: {
      fileId: { type: 'string', required: true, description: '文件 ID（存储目录中的文件名）' },
      projectId: { type: 'string', required: true, description: '所属项目 ID' },
    },
    output: {
      schema: { type: 'json' },
      render: (_args, value) => [{ type: 'text', text: JSON.stringify(value) }],
    },
    async execute(args, exec) {
      chargeToolCall(exec)
      return parseDocument({ fileId: args.fileId, projectId: args.projectId }, { scope: await scopeOf(exec) })
    },
  }))

  ctx.tools.register(defineTool({
    name: 'inloe_result_submit',
    description: '把结构化分析结果一次性回传 INLOE 业务侧（写入结果目录）。写操作，执行前需要人工审批；每任务只提交一次，提交后任务即可结束。',
    parameters: {
      taskId: { type: 'string', required: true, description: '任务 ID（来自用户消息）' },
      result: {
        type: 'object',
        required: true,
        additionalProperties: true,
        description: '结构化结果：status、summary、overview、qualifications[]、scoring{items[]}、keyTerms[]、risks[]、clarifications[]；每条结论带 evidence（section/page/quote）',
      },
    },
    output: {
      schema: { type: 'json' },
      render: (_args, value) => [{ type: 'text', text: JSON.stringify(value) }],
    },
    async execute(args, exec) {
      chargeToolCall(exec)
      const scope = await scopeOf(exec)
      const approval = ctx.get('approval')
      if (!approval) throw new Error('approval 服务不可用，拒绝执行 T3 写入')
      const outcome = await approval.request({
        agent: exec.agent,
        toolName: 'inloe_result_submit',
        callId: exec.callId,
        reason: 'T3 业务写入：分析结果将落盘并供业务侧读回',
        signal: exec.signal,
      })
      if (outcome !== 'allowed-once') {
        const err = new Error(`结果回传未获审批：${outcome}`)
        err.code = `APPROVAL_${String(outcome).toUpperCase()}`
        throw err
      }
      return submitResult({ taskId: args.taskId, result: args.result }, { scope, approvalResolved: true })
    },
  }))
}
