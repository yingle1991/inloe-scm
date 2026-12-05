/**
 * Gateway 进程入口
 * 环境变量：
 *  INLOE_RUNTIME=mock|dsh  运行时选择（默认 mock）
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
const server = createGateway({ runtime, storageRoot: process.env.INLOE_STORAGE_ROOT });

server.listen(port, () => {
  console.log(`[gateway] listening on ${port} runtime=${runtime.name}`);
});

process.on('SIGTERM', () => {
  runtime.cancel?.();
  server.close(() => process.exit(0));
});