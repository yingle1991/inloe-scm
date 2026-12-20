/**
 * 问数回答中的受控界面跳转白名单。
 * 模型只输出 target；URL、按钮文案与权限校验由服务端按白名单生成，
 * 任何 URL、路径、项目 ID 或未知 target 都直接丢弃。
 */
export const BID_ASK_ACTION_LIMIT = 3;

export const BID_ASK_ACTIONS = Object.freeze([
  Object.freeze({ target: 'bid.documents.upload', label: '打开项目文件上传入口' }),
  Object.freeze({ target: 'bid.documents.list', label: '打开项目文件列表' }),
  Object.freeze({ target: 'bid.clauses.list', label: '打开条款归口' }),
  Object.freeze({ target: 'bid.matrix', label: '打开条款分布矩阵' }),
  Object.freeze({ target: 'bid.precheck', label: '打开投标文件事前审核' }),
  Object.freeze({ target: 'bid.findings', label: '打开五档结论复核' }),
  Object.freeze({ target: 'bid.scoring', label: '打开评分测算' }),
  Object.freeze({ target: 'bid.workflow', label: '打开评标流程' }),
  Object.freeze({ target: 'bid.writing', label: '打开标书撰写' }),
  Object.freeze({ target: 'bid.artifacts', label: '打开导出与追溯' }),
  Object.freeze({ target: 'bid.project.overview', label: '打开项目总览' }),
  Object.freeze({ target: 'materials.enterprise', label: '打开企业资料维护' }),
  Object.freeze({ target: 'hr.workbench', label: '打开人资工作台' }),
  Object.freeze({ target: 'tasks.board', label: '打开任务看板' }),
  Object.freeze({ target: 'approvals.list', label: '打开审批待办' }),
]);

const ACTION_LABELS = new Map(BID_ASK_ACTIONS.map((item) => [item.target, item.label]));

function text(value) {
  return typeof value === 'string' ? value.trim() : '';
}

export function normalizeBidAskActions(raw) {
  const actions = [];
  const seen = new Set();
  for (const item of Array.isArray(raw) ? raw : []) {
    if (!item || typeof item !== 'object' || Array.isArray(item)) continue;
    if (text(item.type) !== 'navigate') continue;
    const target = text(item.target);
    if (!ACTION_LABELS.has(target) || seen.has(target)) continue;
    seen.add(target);
    actions.push({ type: 'navigate', target, label: ACTION_LABELS.get(target) });
    if (actions.length >= BID_ASK_ACTION_LIMIT) break;
  }
  return actions;
}
