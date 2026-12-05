/**
 * DSH 握手探针
 * 用法（需 Node >= 24.9 与已安装的 @deepseek-ai/dsh）：
 *   DSH_BIN="../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js" node scripts/probe-dsh.mjs
 */
import { probeHandshake } from '../src/runtime/dsh.mjs';

const result = await probeHandshake({
  dshBin: process.env.DSH_BIN,
  dshHome: process.env.DSH_HOME,
  provider: process.env.DSH_PROVIDER ?? 'deepseek-official',
  model: process.env.DSH_MODEL ?? 'deepseek-flash',
  startupWaitMs: Number(process.env.DSH_STARTUP_WAIT_MS ?? 8000),
});

console.log(JSON.stringify(result, null, 2));
process.exit(result.ok ? 0 : 2);