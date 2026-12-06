// 模拟网关：拉起一个被看门狗登记的“DSH 子进程”，随后常驻等待被 SIGKILL
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { DshWatchdog } from '../../src/runtime/dshWatchdog.mjs';

const sleeper = fileURLToPath(new URL('./watchdog-sleeper.mjs', import.meta.url));
const watchdog = new DshWatchdog();
const child = spawn(process.execPath, [sleeper], { stdio: 'ignore' });
watchdog.track(child.pid);

process.stdout.write(`${JSON.stringify({ parentPid: process.pid, childPid: child.pid })}\n`);
setInterval(() => {}, 1000);
