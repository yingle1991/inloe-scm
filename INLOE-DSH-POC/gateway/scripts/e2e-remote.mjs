/**
 * 远程网关端到端校验（用于容器化 gateway-dsh 实测）
 * 用法：GATEWAY_BASE=http://127.0.0.1:8092 node scripts/e2e-remote.mjs
 * 链路：上传文件 → 建任务 → SSE 等审批 → 审批 → 轮询终态 → 校验 clauses 非空
 * 零依赖，需 Node 18+（内置 fetch / ReadableStream）。
 */
const BASE = process.env.GATEWAY_BASE ?? 'http://127.0.0.1:8092';
const TENANT = process.env.E2E_TENANT ?? 'tenant_001';
const PROJECT = process.env.E2E_PROJECT ?? 'project_001';
const APPROVAL_WAIT_MS = Number(process.env.E2E_APPROVAL_WAIT_MS ?? 180000);
const FINAL_WAIT_MS = Number(process.env.E2E_FINAL_WAIT_MS ?? 240000);

const SAMPLE = `第二章 投标人资格要求
2.1 投标人须具备市政公用工程施工总承包一级及以上资质，并具有有效的安全生产许可证。
2.2 近三年应至少完成 2 项处理规模不小于 5 万吨每日的污水处理工程业绩。
\f第三章 评标办法
3.1 技术标采用暗标，不得出现任何可识别投标人的标记。
3.2 智慧水务平台对接方案满分 8 分，须明确是否包含既有系统改造。
\f第四章 商务要求
4.1 弃土运距不小于 15 公里，费用包含在综合单价内。
4.2 投标保证金 80 万元，须于截止前 48 小时到账。`;

const log = (msg, extra) => console.log(`[e2e-remote] ${msg}${extra ? ' ' + JSON.stringify(extra) : ''}`);

async function api(path, { method = 'GET', body } = {}) {
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers: { 'content-type': 'application/json', 'x-inloe-tenant': TENANT },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  let json;
  try {
    json = JSON.parse(text);
  } catch {
    json = { raw: text };
  }
  return { status: res.status, json };
}

async function waitHealthy(timeoutMs = 120000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    try {
      const r = await api('/healthz');
      if (r.status === 200 && r.json.ok) return r.json;
      last = r.json;
    } catch (err) {
      last = err.message;
    }
    await new Promise((r) => setTimeout(r, 2000));
  }
  throw new Error(`网关未就绪：${JSON.stringify(last)}`);
}

/** 读取 SSE 流，回调每个事件；支持 AbortController 提前结束 */
async function subscribeSse(path, onEvent) {
  const ac = new AbortController();
  const res = await fetch(`${BASE}${path}`, {
    headers: { accept: 'text/event-stream', 'x-inloe-tenant': TENANT },
    signal: ac.signal,
  });
  if (!res.ok || !res.body) throw new Error(`SSE 连接失败 HTTP ${res.status}`);
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  (async () => {
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        let idx;
        while ((idx = buffer.indexOf('\n\n')) >= 0) {
          const frame = buffer.slice(0, idx);
          buffer = buffer.slice(idx + 2);
          const dataLines = frame.split('\n').filter((l) => l.startsWith('data:'));
          if (!dataLines.length) continue; // 注释帧（: connected / : hb）
          try {
            onEvent(JSON.parse(dataLines.map((l) => l.slice(5).trim()).join('\n')));
          } catch {
            // 非 JSON 帧忽略
          }
        }
      }
    } catch {
      // abort 视为正常关闭
    }
  })();
  return () => ac.abort();
}

async function main() {
  const health = await waitHealthy();
  log('0 网关就绪', health);

  const up = await api('/internal/files', {
    method: 'POST',
    body: { filename: '招标文件-容器实测.txt', content: SAMPLE },
  });
  log('1 上传文件', { status: up.status, fileId: up.json.fileId, hash: up.json.hash });
  if (up.status !== 201) throw new Error(`上传失败：${JSON.stringify(up.json)}`);

  const body = {
    tenantId: TENANT,
    projectId: PROJECT,
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req-container-${Date.now()}`,
    input: { fileIds: [up.json.fileId], requirements: '重点识别资格条件和评分标准' },
    context: { knowledgeScope: 'project', approvalRequired: true },
  };
  const created = await api('/internal/agent/tasks', { method: 'POST', body });
  const taskId = created.json.taskId;
  log('2 创建任务', { status: created.status, taskId, state: created.json.state });
  if (!taskId) throw new Error(`建任务失败：${JSON.stringify(created.json)}`);

  const events = [];
  const approval = await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('等待审批请求超时')), APPROVAL_WAIT_MS);
    subscribeSse(created.json.eventsUrl, (evt) => {
      events.push(evt);
      if (evt.type === 'APPROVAL_REQUIRED') {
        clearTimeout(timer);
        resolve(evt.payload);
      }
    }).catch((err) => {
      clearTimeout(timer);
      reject(err);
    });
  });
  log('3 收到审批请求', { approvalId: approval.approvalId, tool: approval.tool, events: events.length });

  const ok = await api(`/internal/agent/tasks/${taskId}/approve`, {
    method: 'POST',
    body: { approvalId: approval.approvalId, decision: 'approve', reviewerId: 'zhang.gong', reason: '容器实测：条款清单核对无误' },
  });
  log('4 提交审批', { status: ok.status, state: ok.json.state });

  const deadline = Date.now() + FINAL_WAIT_MS;
  let final = null;
  while (Date.now() < deadline) {
    final = (await api(`/internal/agent/tasks/${taskId}`)).json;
    if (['COMPLETED', 'FAILED', 'CANCELLED', 'TIMEOUT'].includes(final.state)) break;
    await new Promise((r) => setTimeout(r, 2000));
  }
  log('5 任务终态', { state: final?.state, events: events.length, errorCode: final?.errorCode, lastEventId: final?.lastEventId });

  const result = final?.result ?? {};
  console.log('\n===== 结构化结果摘要 =====');
  console.log(JSON.stringify({
    taskId: result.taskId,
    status: result.status,
    summary: result.summary,
    clauseCount: result.clauses?.length,
    firstClause: result.clauses?.[0],
    promptVersion: result.promptVersion,
    generatedBy: result.generatedBy,
  }, null, 2));
  console.log('\n===== 事件类型序列 =====');
  console.log(events.map((e) => `${e.seq}:${e.type}`).join(' → '));

  const pass =
    final?.state === 'COMPLETED' &&
    (result.clauses?.length ?? 0) > 0 &&
    events.some((e) => e.type === 'RESULT_READY');
  console.log(`\n[e2e-remote] 结论：${pass ? 'PASS' : 'FAIL'}`);
  process.exit(pass ? 0 : 1);
}

main().catch((err) => {
  console.error('[e2e-remote] 失败：', err.message);
  process.exit(1);
});
