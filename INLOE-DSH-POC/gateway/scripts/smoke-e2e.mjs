#!/usr/bin/env node
/**
 * T1 一键 E2E 冒烟（进程内 mock 网关 + UDS）
 *
 * 链路：上传中文招标片段 → 创建任务（需审批）→ SSE 等 APPROVAL_REQUIRED
 *      → 提交审批通过 → 轮询 ≤15s 至 COMPLETED → 校验 state 与 result.schemaVersion。
 *
 * 约束：
 *  - 只走 UDS，socket 名 `smoke-e2e-<pid>.sock`（os.tmpdir()）；
 *  - storageRoot / ownersRoot / scopeRoot / resultRoot 全部 mkdtemp 到 os.tmpdir()，
 *    绝不写 gateway/data 或仓库 data/；
 *  - 失败打印 `SMOKE FAIL <step>` 并以退出码 1 结束，finally 清理 SSE、server、socket 与临时目录。
 *
 * 用法：node scripts/smoke-e2e.mjs（或 npm run smoke）
 */
import path from 'node:path';
import { tmpdir } from 'node:os';
import { mkdtemp, rm } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import { request, openSse, cleanupSocket, jsonHeaders } from '../test/uds-client.mjs';

const TENANT = 'tenant_001';
const PROJECT = 'project_001';
const STEP_TIMEOUT_MS = 15000;
const TENDER_SCHEMA = 'tender-analysis/v1';

const SAMPLE = `第二章 投标人资格要求
2.1 投标人须具备市政公用工程施工总承包一级及以上资质，并具有有效的安全生产许可证。
2.2 近三年应至少完成 2 项处理规模不小于 5 万吨每日的污水处理工程业绩。
\f第三章 评标办法
3.1 技术标采用暗标，不得出现任何可识别投标人的标记。
3.2 智慧水务平台对接方案满分 8 分，须明确是否包含既有系统改造。
\f第四章 商务要求
4.1 弃土运距不小于 15 公里，费用包含在综合单价内。
4.2 投标保证金 80 万元，须于截止前 48 小时到账。`;

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

class StepError extends Error {
  constructor(step, message) {
    super(message);
    this.step = step;
  }
}

const fail = (step, message) => {
  throw new StepError(step, message);
};

const stateOf = (res) => {
  const state = res?.json?.state ?? null;
  const code = res?.json?.error?.code ?? res?.json?.errorCode ?? null;
  return `${state ?? 'unknown'}${code ? `（${code}）` : ''}`;
};

async function main() {
  const startedAt = Date.now();
  const root = await mkdtemp(path.join(tmpdir(), `inloe-smoke-e2e-${process.pid}-`));
  const sock = path.join(tmpdir(), `smoke-e2e-${process.pid}.sock`);
  cleanupSocket(sock); // 清理上次异常退出的残留 socket

  const dirs = {
    files: path.join(root, 'files'),
    owners: path.join(root, 'file-owners'),
    scopes: path.join(root, 'scopes'),
    results: path.join(root, 'results'),
  };

  // 插件（parse-document / result-submit）在模块加载时读取这些环境变量定根目录，
  // 因此必须在动态 import 之前指向临时目录，避免写入仓库 data/。
  process.env.INLOE_STORAGE_ROOT = dirs.files;
  process.env.INLOE_FILE_OWNER_ROOT = dirs.owners;
  process.env.INLOE_SCOPE_ROOT = dirs.scopes;
  process.env.INLOE_RESULT_ROOT = dirs.results;

  let server = null;
  let sse = null;
  let exitCode = 0;

  try {
    const [{ default: createGateway }, { default: MockRuntime }] = await Promise.all([
      import('../src/server.mjs'),
      import('../src/runtime/mock.mjs'),
    ]);

    server = createGateway({
      runtime: new MockRuntime({ stepDelayMs: 25 }),
      storageRoot: dirs.files,
      ownersRoot: dirs.owners,
      scopeRoot: dirs.scopes,
      resultRoot: dirs.results,
      stateStore: 'memory',
    });
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(sock, resolve);
    });
    await server.gateway?.ready;

    const conn = { socketPath: sock };
    const headers = jsonHeaders(TENANT);

    // 1. 上传中文招标片段
    const up = await request({
      ...conn,
      method: 'POST',
      path: '/internal/files',
      headers,
      body: { filename: '招标文件-冒烟.txt', content: SAMPLE },
    });
    if (up.status !== 201 || !up.json?.fileId) {
      fail('upload', `上传文件失败：HTTP ${up.status} ${up.json?.error?.code ?? up.text.slice(0, 120)}`);
    }

    // 2. 创建需审批的任务
    const clientRequestId = `smoke-${randomUUID()}`;
    const created = await request({
      ...conn,
      method: 'POST',
      path: '/internal/agent/tasks',
      headers,
      body: {
        tenantId: TENANT,
        projectId: PROJECT,
        taskType: 'BID_DOCUMENT_ANALYSIS',
        agentProfile: 'bid-analysis',
        clientRequestId,
        input: { fileIds: [up.json.fileId] },
        context: { approvalRequired: true, knowledgeScope: 'project' },
      },
    });
    if (created.status !== 202 || !created.json?.taskId) {
      fail('create-task', `创建任务失败：HTTP ${created.status} ${created.json?.error?.code ?? created.text.slice(0, 120)}`);
    }
    const taskId = created.json.taskId;

    // 3. 订阅 SSE，等待 APPROVAL_REQUIRED（≤15s）
    const events = [];
    const approval = await new Promise((resolve, reject) => {
      let settled = false;
      const timer = setTimeout(
        () => finish(reject, new StepError('approval-required', `等待 APPROVAL_REQUIRED 超时 ${STEP_TIMEOUT_MS}ms`)),
        STEP_TIMEOUT_MS,
      );
      const finish = (fn, value) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        fn(value);
      };
      sse = openSse({
        ...conn,
        path: created.json.eventsUrl,
        headers,
        onEvent: (evt) => {
          if (!evt) return;
          events.push(evt);
          if (evt.type === 'APPROVAL_REQUIRED') finish(resolve, evt.payload ?? {});
          else if (evt.type === 'ERROR_RAISED') {
            finish(reject, new StepError('approval-required', `任务报错：${evt.payload?.code ?? 'UNKNOWN'}`));
          }
        },
      });
      sse.req?.on('error', (err) => {
        finish(reject, new StepError('approval-required', `SSE 连接失败：${err.message}`));
      });
    });
    if (!approval?.approvalId) fail('approval-required', 'APPROVAL_REQUIRED 事件缺少 approvalId');

    const waiting = await request({ ...conn, path: `/internal/agent/tasks/${taskId}`, headers });
    if (waiting.json?.state !== 'WAITING_APPROVAL') {
      fail('approval-required', `审批请求已发出但任务状态为 ${stateOf(waiting)}`);
    }

    // 4. 提交审批通过
    const approved = await request({
      ...conn,
      method: 'POST',
      path: `/internal/agent/tasks/${taskId}/approve`,
      headers,
      body: {
        approvalId: approval.approvalId,
        decision: 'approve',
        reviewerId: 'smoke-e2e',
        reason: '冒烟链路自动审批：条款清单核对无误',
      },
    });
    if (approved.status !== 200) {
      fail('approve', `审批提交失败：HTTP ${approved.status} ${approved.json?.error?.code ?? approved.text.slice(0, 120)}`);
    }

    // 5. SSE/轮询等待 COMPLETED（≤15s）
    let final = null;
    const deadline = Date.now() + STEP_TIMEOUT_MS;
    for (;;) {
      const poll = await request({ ...conn, path: `/internal/agent/tasks/${taskId}`, headers });
      if (poll.status === 200) {
        final = poll.json;
        if (final.state === 'COMPLETED') break;
        if (['FAILED', 'CANCELLED', 'TIMEOUT'].includes(final.state)) {
          fail('complete', `任务进入非成功终态：${final.state}${final.errorCode ? ` ${final.errorCode}` : ''}`);
        }
      }
      if (Date.now() >= deadline) {
        fail('complete', `等待 COMPLETED 超时 ${STEP_TIMEOUT_MS}ms，当前 ${stateOf(poll)}，已收事件 ${events.length} 条`);
      }
      await sleep(100);
    }

    // 6. 断言终态与结果契约
    const detail = await request({ ...conn, path: `/internal/agent/tasks/${taskId}`, headers });
    if (detail.json?.state !== 'COMPLETED') {
      fail('assert-result', `GET 详情状态为 ${stateOf(detail)}，期望 COMPLETED`);
    }
    const result = detail.json.result ?? {};
    if (result.schemaVersion !== TENDER_SCHEMA) {
      fail('assert-result', `result.schemaVersion=${result.schemaVersion ?? '缺失'}，期望 ${TENDER_SCHEMA}`);
    }

    console.log('SMOKE PASS');
    console.log(
      JSON.stringify(
        {
          taskId,
          state: detail.json.state,
          schemaVersion: result.schemaVersion,
          resultStatus: result.status ?? '-',
          qualifications: result.qualifications?.length ?? 0,
          scoringItems: result.scoring?.items?.length ?? 0,
          risks: result.risks?.length ?? 0,
          events: events.length,
          approvals: detail.json.approvals?.length ?? 0,
          elapsedMs: Date.now() - startedAt,
        },
        null,
        2,
      ),
    );
  } catch (err) {
    exitCode = 1;
    console.error(`SMOKE FAIL ${err.step ?? 'unknown'}`);
    console.error(`  ${err.message}`);
  } finally {
    try {
      sse?.close();
    } catch {
      /* 已关闭 */
    }
    if (server) {
      server.closeAllConnections?.();
      await new Promise((resolve) => {
        const done = () => resolve();
        server.close(done);
        setTimeout(done, 2000).unref?.();
      });
    }
    cleanupSocket(sock);
    try {
      await rm(root, { recursive: true, force: true });
    } catch (err) {
      console.error(`[smoke] 临时目录清理失败：${root} ${err.message}`);
    }
  }

  process.exit(exitCode);
}

main().catch((err) => {
  console.error('SMOKE FAIL unknown');
  console.error(`  ${err?.stack ?? err}`);
  process.exit(1);
});
