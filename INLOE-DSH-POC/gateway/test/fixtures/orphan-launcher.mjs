// 模拟“网关被强杀”：拉起带 owner 环境标记的 DSH 进程后自身退出，让子进程被 reparent 到 init
import { spawn } from 'node:child_process';

const [script, ownerPid] = process.argv.slice(2);
const child = spawn(process.execPath, [script, '--profile', 'sdk'], {
  stdio: 'ignore',
  env: { ...process.env, INLOE_GW_OWNER_PID: ownerPid, INLOE_GW_OWNER_INSTANCE: 'orphan-test' },
});
child.unref();

process.stdout.write(`${child.pid}\n`, () => process.exit(0));
