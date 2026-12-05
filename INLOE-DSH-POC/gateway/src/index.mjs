/**
 * Gateway 进程入口
 * 环境变量：
 *  INLOE_RUNTIME=mock|dsh  运行时选择（默认 mock）
 *  INLOE_DSH_MAX_PROCESSES / INLOE_DSH_MAX_PROCESSES_PER_TENANT  进程池并发上限（默认 8 / 4）
 *  INLOE_DSH_STARTUP_TIMEOUT_MS / INLOE_DSH_QUEUE_TIMEOUT_MS     握手与排队超时（默认 8000 / 30000）
 *  INLOE_STATE_STORE=memory|mysql  任务仓储（默认 memory）
 *  INLOE_REDIS_URL           Redis Pub/Sub 地址；多副本时必填，单副本不配也能回放
 *  INLOE_INSTANCE_ID         副本标识（默认自动生成），用于过滤自身广播
 *  INLOE_RECOVER_ON_START   启动时恢复未终结任务（默认 1；多副本滚动发布须只在单副本开启）
 *  INLOE_RESULT_ROOT        结果文件目录（启动时清理残留 .tmp）
 *  PORT                     监听端口（默认 8090）
 *  INLOE_STORAGE_ROOT       文件存储目录
 */
import createGateway from './server.mjs';
import MockRuntime from './runtime/mock.mjs';
import DshRuntime from './runtime/dsh.mjs';

const useDsh = process.env.INLOE_RUNTIME === 'dsh';
const runtime = useDsh
  ? new DshRuntime({
      dshBin: process.env.DSH_BIN,
      dshHome: process.env.DSH_HOME,
      provider: process.env.DSH_PROVIDER,
      model: process.env.DSH_MODEL,
    })
  : new MockRuntime({ stepDelayMs: Number(process.env.MOCK_STEP_DELAY_MS ?? 60) });

const port = Number(process.env.PORT ?? 8090);
const server = createGateway({
  runtime,
  storageRoot: process.env.INLOE_STORAGE_ROOT,
  recoverOnStart: process.env.INLOE_RECOVER_ON_START !== '0',
});

server.gateway.ready
  .then((summary) => {
    if (summary) {
      console.log(
        `[gateway] recovery scanned=${summary.scanned} requeued=${summary.requeued.length} ` +
          `timedOut=${summary.timedOut.length} failed=${summary.failed.length} ` +
          `executionsClosed=${summary.executionsClosed} tempFilesRemoved=${summary.tempFilesRemoved}`,
      );
    }
    server.listen(port, () => {
      console.log(`[gateway] listening on ${port} runtime=${runtime.name}`);
    });
  })
  .catch((err) => {
    console.error('[gateway] startup recovery failed', err.code ?? err.message);
    process.exit(1);
  });

process.on('SIGTERM', () => {
  runtime.cancel?.();
  server.close(() => process.exit(0));
});