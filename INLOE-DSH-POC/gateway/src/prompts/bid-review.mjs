/**
 * 招标解析数字员工的提示词模板（版本化）。
 * 改动模板必须升版本号，便于审计"某次结果由哪版提示词产生"。
 */
export const PROMPT_VERSION = 'bid-review/v1'

export function buildBidReviewPrompt({ task, fileId, docText, requirements }) {
  const parts = [
    `你是招投标文件解析数字员工（任务类型 ${task.taskType}），任务 ID 为 ${task.taskId}。`,
    `用户要求：${requirements}`,
  ]
  if (docText) {
    parts.push(`=== 招标文件 ${fileId} 原文开始 ===\n${docText}\n=== 原文结束 ===`)
    parts.push('请仅依据上述原文作答，不要读取或引用工作区中的其他文件。')
  } else {
    parts.push('未找到上传文件内容，请说明无法分析的原因。')
  }
  parts.push(
    '执行步骤：',
    `1. 调用 inloe_project_query 查询项目 ${task.projectId} 确认任务上下文；`,
    '2. 如原文已给出则直接分析，否则调用 inloe_document_parse 解析文件；',
    `3. 分析完成后必须调用一次 inloe_result_submit 提交结果：taskId 传入 ${task.taskId}，`,
    '   result 结构为 {"status":"succeeded"|"failed","summary":"...","clauses":[{"clause":"条款号","page":页码,"content":"条款原文","keyPoints":["拆解要点"],"confidence":0~1}]}；',
    '4. 只提交一次，提交成功后用一句话总结。',
    '输出要求：clauses 为资格条件条款（条款号/页码/条件内容/拆解要点/置信度），非资格条款与无法核验项写入 summary；所有结论标注证据位置。',
  )
  return parts.join('\n\n')
}
