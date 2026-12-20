/**
 * Gateway 进程入口
 * 环境变量：
 *  INLOE_RUNTIME=mock|dsh  运行时选择（默认 mock）
 *  INLOE_DSH_MAX_PROCESSES / INLOE_DSH_MAX_PROCESSES_PER_TENANT  进程池并发上限（默认 8 / 4）
 *  INLOE_DSH_STARTUP_TIMEOUT_MS / INLOE_DSH_QUEUE_TIMEOUT_MS     握手与排队超时（默认 8000 / 30000）
 *  INLOE_APPROVAL_TIMEOUT_MINUTES  审批超时分钟数（0 关闭，默认 0）
 *  INLOE_STATE_STORE=memory|mysql  任务仓储（默认 memory）
 *  INLOE_REDIS_URL           Redis Pub/Sub 地址；多副本时必填，单副本不配也能回放
 *  INLOE_INSTANCE_ID         副本标识（默认自动生成），用于过滤自身广播与任务归属
 *  INLOE_OWNER_LEASE_MS      任务归属租约（默认 30000）；心跳超时的任务可被其他副本接管
 *  INLOE_RECOVER_ON_START   启动时接管无主/过期任务并开启孤儿扫描（默认 1）
 *  INLOE_RESULT_ROOT        结果文件目录（启动时清理残留 .tmp）
 *  PORT                     监听端口（默认 8090）
 *  INLOE_STORAGE_ROOT       文件存储目录
 */
import createGateway from './server.mjs';
import MockRuntime from './runtime/mock.mjs';
import DshRuntime from './runtime/dsh.mjs';
import { ModelSettings } from './modelSettings.mjs';
import { createSolutionSkillStore } from './store/skillStore.mjs';
import { reapOrphanDshProcesses } from './runtime/orphanReaper.mjs';

const useDsh = process.env.INLOE_RUNTIME === 'dsh';
const stateStoreMode = process.env.INLOE_STATE_STORE ?? 'memory';
const skillStore = createSolutionSkillStore({
  mode: stateStoreMode === 'mysql' ? 'mysql' : 'memory',
  env: process.env,
});
const runtime = useDsh
  ? new DshRuntime({
      dshBin: process.env.DSH_BIN,
      dshHome: process.env.DSH_HOME,
      provider: process.env.DSH_PROVIDER,
      model: process.env.DSH_MODEL,
      modelSettings: new ModelSettings(),
      skillStore,
      dshProfile: process.env.INLOE_DSH_PROFILE,
    })
  : new MockRuntime({ stepDelayMs: Number(process.env.MOCK_STEP_DELAY_MS ?? 60) });

// 先清掉上一个网关实例被强杀后遗留的 DSH 孤儿，再开始接管任务
if (useDsh) {
  const sweep = await reapOrphanDshProcesses({
    dshBin: runtime.dshBin,
    log: (line) => console.log(line),
  });
  console.log(
    `[gateway] orphan sweep scanned=${sweep.scanned} matched=${sweep.matched} ` +
      `reaped=${sweep.reaped.length} kept=${sweep.kept.length}`,
  );
}

const port = Number(process.env.PORT ?? 8090);
const server = createGateway({
  runtime,
  skillStore,
  storageRoot: process.env.INLOE_STORAGE_ROOT,
  recoverOnStart: process.env.INLOE_RECOVER_ON_START !== '0',
});

server.gateway.ready
  .then((summary) => {
    if (summary) {
      console.log(
        `[gateway] recovery scanned=${summary.scanned} skipped=${summary.skipped ?? 0} ` +
          `requeued=${summary.requeued.length} timedOut=${summary.timedOut.length} ` +
          `approvalWaiting=${summary.approvalWaiting?.length ?? 0} ` +
          `failed=${summary.failed.length} executionsClosed=${summary.executionsClosed} ` +
          `tempFilesRemoved=${summary.tempFilesRemoved}`,
      );
    }
    server.listen(port, () => {
      console.log(
        `[gateway] listening on ${port} runtime=${runtime.name} instance=${server.gateway.instanceId}`,
      );
    });
  })
  .catch((err) => {
    console.error('[gateway] startup recovery failed', err.code ?? err.message);
    process.exit(1);
  });

process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));

let shuttingDown = false;
async function shutdown(signal) {
  // 先置 draining：/readyz 立即失败，K8s 停止转发新流量；新任务请求返回 503 GW_DRAINING
  if (shuttingDown) return;
  shuttingDown = true;
  server.gateway.setDraining(true);
  const drainTimeoutMs = Number(process.env.INLOE_DRAIN_TIMEOUT_MS ?? 20000);
  console.log(`[gateway] ${signal} draining timeout=${drainTimeoutMs}ms`);

  // 在途任务尽量跑完；排队任务保留在 DB，由另一副本按租约接管，不在此主动取消
  const result = await server.gateway.waitForIdle({ timeoutMs: drainTimeoutMs });
  if (result.idle) {
    console.log('[gateway] drained: no local unfinished tasks');
  } else {
    console.log(
      `[gateway] drain timeout remaining=${result.remaining ?? 'db-unavailable'} ` +
        `active=${result.active ?? 'n/a'} reason=${result.reason ?? 'timeout'}，终止本地运行进程`,
    );
    runtime.cancel?.();
  }

  // 先断开 SSE 长连接，server.close 才能等到在途请求结束
  server.gateway.closeSse();
  server.close(() => process.exit(0));
  const force = setTimeout(() => process.exit(0), Math.min(5000, Math.max(1000, Math.floor(drainTimeoutMs / 4))));
  force.unref?.();
}