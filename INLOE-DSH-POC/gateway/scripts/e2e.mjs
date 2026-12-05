/**
 * POC 端到端链路（对应 V2.0 文档 12.3 唯一验收链路）
 * 上传招标文件 → 创建任务 → SSE 事件流 → 人工审批 → 结构化结果 → 幂等复验
 * 传输默认 UDS（兼容 TCP 回环被隔离的环境）；INLOE_E2E_TRANSPORT=tcp 走 TCP 回环。
 * 两种传输都经真实 http.Server 与 SSE 响应。
 */
import createGateway from '../src/server.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { request, openSse, socketPathFor, cleanupSocket, jsonHeaders } from '../test/uds-client.mjs';

const TENANT = 'tenant_001';
const PROJECT = 'project_001';

const SAMPLE = `第二章 投标人资格要求
2.1 投标人须具备市政公用工程施工总承包一级及以上资质，并具有有效的安全生产许可证。
2.2 近三年应至少完成 2 项处理规模不小于 5 万吨每日的污水处理工程业绩。
\f第三章 评标办法
3.1 技术标采用暗标，不得出现任何可识别投标人的标记。
3.2 智慧水务平台对接方案满分 8 分，须明确是否包含既有系统改造。
\f第四章 商务要求
4.1 弃土运距不小于 15 公里，费用包含在综合单价内。
4.2 投标保证金 80 万元，须于截止前 48 小时到账。`;

const log = (msg, extra) => console.log(`[e2e] ${msg}${extra ? ' ' + JSON.stringify(extra) : ''}`);

async function main() {
  const transport = process.env.INLOE_E2E_TRANSPORT === 'tcp' ? 'tcp' : 'uds';
  const sock = transport === 'uds' ? socketPathFor('e2e') : null;
  const server = createGateway({
    runtime: new MockRuntime({ stepDelayMs: 40 }),
    storageRoot: new URL('../data/files', import.meta.url).pathname,
  });
  await new Promise((r) => server.listen(sock ?? { host: '127.0.0.1', port: 0 }, r));
  const conn = sock ? { socketPath: sock } : { host: '127.0.0.1', port: server.address().port };
  log(`传输：${transport}${sock ? ` ${sock}` : ` 127.0.0.1:${conn.port}`}`);
  const headers = jsonHeaders(TENANT);
  let sse;

  try {
    const up = await request({
      ...conn,
      method: 'POST',
      path: '/internal/files',
      headers,
      body: { filename: '招标文件-V1.0.txt', content: SAMPLE },
    });
    log('1 上传文件', { status: up.status, fileId: up.json.fileId, hash: up.json.hash, size: up.json.size });

    const body = {
      tenantId: TENANT,
      projectId: PROJECT,
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      clientRequestId: `req-${Date.now()}`,
      input: { fileIds: [up.json.fileId], requirements: '重点识别资格条件和评分标准' },
      context: { knowledgeScope: 'project', approvalRequired: true },
    };
    const created = await request({ ...conn, method: 'POST', path: '/internal/agent/tasks', headers, body });
    const taskId = created.json.taskId;
    log('2 创建任务', { status: created.status, taskId, state: created.json.state });

    const events = [];
    const approval = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('等待审批请求超时')), 15000);
      sse = openSse({
        ...conn,
        path: created.json.eventsUrl,
        headers,
        onEvent: (evt) => {
          if (!evt) return;
          events.push(evt);
          if (evt.type === 'APPROVAL_REQUIRED') {
            clearTimeout(timer);
            resolve(evt.payload);
          }
        },
      });
    });

    const waiting = await request({ ...conn, path: `/internal/agent/tasks/${taskId}`, headers });
    log('3 收到审批请求', { approvalId: approval.approvalId, state: waiting.json.state, events: events.length });

    const ok = await request({
      ...conn,
      method: 'POST',
      path: `/internal/agent/tasks/${taskId}/approve`,
      headers,
      body: { approvalId: approval.approvalId, decision: 'approve', reviewerId: 'zhang.gong', reason: '条款清单核对无误' },
    });
    log('4 提交审批', { status: ok.status, state: ok.json.state });

    let final = null;
    for (let i = 0; i < 100; i += 1) {
      final = (await request({ ...conn, path: `/internal/agent/tasks/${taskId}`, headers })).json;
      if (['COMPLETED', 'FAILED', 'CANCELLED', 'TIMEOUT'].includes(final.state)) break;
      await new Promise((r) => setTimeout(r, 50));
    }
    sse?.close();
    log('5 任务终态', { state: final.state, events: events.length, lastEventId: final.lastEventId });

    const replay = await request({ ...conn, method: 'POST', path: '/internal/agent/tasks', headers, body });
    log('6 幂等复验', { status: replay.status, replayed: replay.json.replayed, sameTask: replay.json.taskId === taskId });

    const result = final.result ?? {};
    console.log('\n===== 结构化结果摘要 =====');
    console.log(JSON.stringify({
      taskId: result.taskId,
      status: result.status,
      project: result.project,
      summary: result.summary,
      clauseCount: result.clauses?.length,
      firstClause: result.clauses?.[0],
      generatedBy: result.generatedBy,
    }, null, 2));

    console.log('\n===== 事件类型序列 =====');
    console.log(events.map((e) => `${e.seq}:${e.type}`).join(' → '));

    const pass = final.state === 'COMPLETED' && result.clauses?.length > 0 && replay.json.replayed === true;
    console.log(`\n[e2e] 结论：${pass ? 'PASS' : 'FAIL'}`);
    server.closeAllConnections?.();
    server.close();
    if (sock) cleanupSocket(sock);
    process.exit(pass ? 0 : 1);
  } catch (err) {
    console.error('[e2e] 失败：', err.message);
    sse?.close();
    server.closeAllConnections?.();
    server.close();
    if (sock) cleanupSocket(sock);
    process.exit(1);
  }
}

main();