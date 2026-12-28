/**
 * inloe-tools：把 INLOE 招投标工具注册进 DSH 插件树。
 * 工具实现复用 plugins/inloe-demo-plugin 的 handler，保证 mock / 进程内 / 插件树三条路径行为一致。
 * B5 起按任务白名单动态注册：legacy 三工具给解析员工，Java 招采/数仓/知识库工具按 profile 白名单注册。
 * 非 T1 工具执行前通过 approval 服务向 SDK 客户端发起审批（网关统一按 T3 记录）。
 */
import { createRequire } from 'node:module'
import { queryProject } from '../../inloe-demo-plugin/src/tools/project-query.mjs'
import { parseDocument } from '../../inloe-demo-plugin/src/tools/parse-document.mjs'
import { submitResult } from '../../inloe-demo-plugin/src/tools/result-submit.mjs'
import { TASK_ID_PATTERN, loadTaskScope } from '../../inloe-demo-plugin/src/sandbox.mjs'
import { APP_BUILDER_TOOLS, ASSISTANT_TOOLS, DATAHUB_TOOLS, HR_ONTOLOGY_TOOLS, INLOE_TOOLS, LEDGER_QUERY_TOOLS, LEGACY_TOOL_ALLOWLIST, PROCUREMENT_ONTOLOGY_TOOLS, QIANFAN_DB_QUERY_TOOLS } from '../../inloe-demo-plugin/src/bid-catalog.mjs'
import {
  assertTaskToolAllowed,
  bidToolsRequested,
  invokeBidTool,
  taskToolAllowlist,
} from '../../inloe-demo-plugin/src/tools/bid-tool.mjs'
import { queryProcurementOntology } from '../../inloe-demo-plugin/src/tools/ontology-query.mjs'

// 插件部署在 DSH 安装目录之外，裸导入无法解析；以 DSH 入口为基准解析依赖。
const dshRequire = createRequire(
  process.env.DSH_BIN
    ?? new URL('../../../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js', import.meta.url),
)
const { defineTool } = await import(dshRequire.resolve('@deepseek-ai/dsh-tools'))

export const name = 'inloe-tools'
export const inject = ['tools']

const TASK_ALLOWLIST = taskToolAllowlist()
const BID_TASK = bidToolsRequested(TASK_ALLOWLIST)
const APP_TASK = Array.isArray(TASK_ALLOWLIST) && TASK_ALLOWLIST.some((name) => name.startsWith('inloe_app_'))
const APP_FILES_REQUIRE_APPROVAL = process.env.INLOE_APP_FILES_REQUIRE_APPROVAL === 'true'

// 每任务工具调用配额：DSH 插件树内的调用不经过网关 ctx.tool，需在本层独立计数
const MAX_TOOL_CALLS = Number(process.env.INLOE_MAX_TOOL_CALLS_PER_TASK) > 0
  ? Number(process.env.INLOE_MAX_TOOL_CALLS_PER_TASK)
  : BID_TASK ? 32 : 16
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

// 无环境变量时保持旧行为（legacy 全注册）；有白名单时严格只注册清单内工具。
function shouldRegister(name) {
  if (!TASK_ALLOWLIST) return LEGACY_TOOL_ALLOWLIST.includes(name)
  return TASK_ALLOWLIST.includes(name)
}

async function requestWriteApproval(ctx, exec, toolName, reason) {
  const approval = ctx.get('approval')
  if (!approval) throw new Error('approval 服务不可用，拒绝执行 T3 写入')
  const outcome = await approval.request({
    agent: exec.agent,
    toolName,
    callId: exec.callId,
    reason,
    signal: exec.signal,
  })
  if (outcome !== 'allowed-once') {
    const err = new Error(`操作未获审批：${outcome}`)
    err.code = `APPROVAL_${String(outcome).toUpperCase()}`
    throw err
  }
}

function jsonOutput() {
  return {
    schema: { type: 'json' },
    render: (_args, value) => [{ type: 'text', text: JSON.stringify(value) }],
  }
}

export function apply(ctx) {
  if (shouldRegister('inloe_project_query')) {
    ctx.tools.register(defineTool({
      name: 'inloe_project_query',
      description: '查询 INLOE 招投标项目基础信息（名称、投标角色、截止时间、阶段）。只读，用于确认任务上下文。',
      parameters: {
        projectId: { type: 'string', required: true, description: '项目 ID，如 project_001' },
      },
      output: jsonOutput(),
      async execute(args, exec) {
        chargeToolCall(exec)
        assertTaskToolAllowed('inloe_project_query')
        return queryProject({ projectId: args.projectId }, { scope: await scopeOf(exec) })
      },
    }))
  }

  if (shouldRegister('inloe_document_parse')) {
    ctx.tools.register(defineTool({
      name: 'inloe_document_parse',
      description: '解析 INLOE 招标文件，返回带页码与条款号的结构化文本块（证据可定位）。只读。',
      parameters: {
        fileId: { type: 'string', required: true, description: '文件 ID（存储目录中的文件名）' },
        projectId: { type: 'string', required: true, description: '所属项目 ID' },
      },
      output: jsonOutput(),
      async execute(args, exec) {
        chargeToolCall(exec)
        assertTaskToolAllowed('inloe_document_parse')
        return parseDocument({ fileId: args.fileId, projectId: args.projectId }, { scope: await scopeOf(exec) })
      },
    }))
  }

  if (shouldRegister('inloe_result_submit')) {
    ctx.tools.register(defineTool({
      name: 'inloe_result_submit',
      description: APP_TASK
        ? '把本次应用工坊的交付摘要（appId、名称、版本、部署状态、访问 URL）回传 INLOE 应用工坊；每任务只提交一次。'
        : '把结构化分析结果一次性回传 INLOE 业务侧（写入结果目录）。写操作，执行前需要人工审批；每任务只提交一次，提交后任务即可结束。',
      parameters: {
        taskId: { type: 'string', required: true, description: '任务 ID（来自用户消息）' },
        result: {
          type: 'string',
          required: true,
          description: '结构化结果的 JSON 字符串（必须传字符串，不要传嵌套对象，不要加 Markdown 代码围栏）：将任务提示词中的结果信封/结构序列化为紧凑 JSON 字符串传入，例如 "{\\"status\\":\\"ok\\",\\"data\\":{...},\\"issues\\":[]}"。以任务提示词中的结果契约为准——BBMG 工作流信封 {status,data,issues}；行业方案信封 {status,data:{summary,decision,next_steps[],risk_notes[],citations[]},issues[]}；招标解析结构 {status,summary,overview,qualifications[],scoring{items[]},keyTerms[],risks[],clarifications[]}（每条结论带 evidence）',
        },
      },
      output: jsonOutput(),
      async execute(args, exec) {
        chargeToolCall(exec)
        assertTaskToolAllowed('inloe_result_submit')
        const scope = await scopeOf(exec)
        // 应用工坊的 T3 副作用（部署/访问/删除等）已逐项审批，最终交付摘要不再二次审批
        if (!APP_TASK) {
          await requestWriteApproval(ctx, exec, 'inloe_result_submit',
            'T3 业务写入：分析结果将落盘并供业务侧读回')
        }
        return submitResult({ taskId: args.taskId, result: args.result }, { scope, approvalResolved: true })
      },
    }))
  }

  for (const tool of [...INLOE_TOOLS, ...LEDGER_QUERY_TOOLS, ...DATAHUB_TOOLS, ...QIANFAN_DB_QUERY_TOOLS, ...ASSISTANT_TOOLS]) {
    if (!shouldRegister(tool.name)) continue
    ctx.tools.register(defineTool({
      name: tool.name,
      description: `[${tool.level}] ${tool.title}：${tool.description}`,
      parameters: {
        params: {
          type: 'object',
          required: true,
          additionalProperties: true,
          description: `Java 内部工具参数对象：${tool.params}`,
        },
      },
      output: jsonOutput(),
      async execute(args, exec) {
        chargeToolCall(exec)
        assertTaskToolAllowed(tool.name)
        if (tool.level !== 'T1') {
          await requestWriteApproval(ctx, exec, tool.name,
            `T3 写操作：${tool.title}（${tool.name}）执行前需业务确认`)
        }
        return invokeBidTool(tool.name, args?.params ?? {}, { signal: exec.signal })
      },
    }))
  }

  for (const tool of APP_BUILDER_TOOLS) {
    if (!shouldRegister(tool.name)) continue
    ctx.tools.register(defineTool({
      name: tool.name,
      description: `[${tool.level}] ${tool.title}：${tool.description}`,
      parameters: {
        params: {
          type: 'object',
          required: true,
          additionalProperties: true,
          description: `应用工坊工具参数对象：${tool.params}`,
        },
      },
      output: jsonOutput(),
      async execute(args, exec) {
        chargeToolCall(exec)
        assertTaskToolAllowed(tool.name)
        const needsApproval = tool.level === 'T3'
          || (tool.level === 'T2' && APP_FILES_REQUIRE_APPROVAL)
        if (needsApproval) {
          await requestWriteApproval(ctx, exec, tool.name,
            `T3 应用操作：${tool.title}（${tool.name}）执行前需用户确认`)
        }
        return invokeBidTool(tool.name, args?.params ?? {}, { signal: exec.signal })
      },
    }))
  }

  for (const tool of PROCUREMENT_ONTOLOGY_TOOLS) {
    if (!shouldRegister(tool.name)) continue
    ctx.tools.register(defineTool({
      name: tool.name,
      description: `[${tool.level}] ${tool.title}：${tool.description}`,
      parameters: {
        params: {
          type: 'object',
          required: true,
          additionalProperties: true,
          description: `本地只读本体工具参数对象：${tool.params}`,
        },
      },
      output: jsonOutput(),
      async execute(args, exec) {
        chargeToolCall(exec)
        assertTaskToolAllowed(tool.name)
        return queryProcurementOntology(args?.params ?? {})
      },
    }))
  }
}
