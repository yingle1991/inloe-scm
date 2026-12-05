/**
 * inloe-demo-plugin：招投标演示插件（POC 版）
 * 三类工具：项目查询（T1）、文档解析（T1）、结果回传（T3）
 * 契约要求（文档 6.3）：输入输出声明、权限校验、可审计、保留页码、区分证据与推断。
 */
import { parseDocument } from './tools/parse-document.mjs';
import { submitResult } from './tools/result-submit.mjs';
import { queryProject } from './tools/project-query.mjs';

export const manifest = {
  name: 'inloe-demo-plugin',
  version: '0.1.0',
  tools: [
    {
      name: 'inloe_project_query',
      level: 'T1',
      description: '查询项目基础信息，用于确认任务上下文',
      handler: queryProject,
    },
    {
      name: 'inloe_document_parse',
      level: 'T1',
      description: '解析招标文件，返回带页码与条款号的结构化块',
      handler: parseDocument,
    },
    {
      name: 'inloe_result_submit',
      level: 'T3',
      description: '回传结构化结果给 INLOE 业务侧，需审批后方可入库',
      handler: submitResult,
    },
  ],
};

export function getTool(name) {
  const tool = manifest.tools.find((t) => t.name === name);
  if (!tool) {
    const err = new Error(`工具未注册：${name}`);
    err.code = 'TOOL_NOT_FOUND';
    throw err;
  }
  return tool;
}

export async function invoke(name, args, ctx = {}) {
  const tool = getTool(name);
  if (ctx.allowlist && !ctx.allowlist.includes(name)) {
    const err = new Error(`工具不在任务白名单：${name}`);
    err.code = 'TOOL_NOT_ALLOWED';
    err.status = 400;
    throw err;
  }
  const started = Date.now();
  const output = await tool.handler(args, ctx);
  return {
    tool: name,
    level: tool.level,
    durationMs: Date.now() - started,
    output,
  };
}

export default { manifest, invoke, getTool };