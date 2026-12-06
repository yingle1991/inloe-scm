/**
 * 孤儿看门狗管理端：每个网关进程最多一个 detached 看门狗，按 pid 登记 DSH 子进程。
 * 不阻塞网关退出（unref），网关被 SIGKILL 时看门狗收到 IPC 断开后清杀登记进程。
 */
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const DEFAULT_SCRIPT = fileURLToPath(new URL('./dshWatchdogMain.mjs', import.meta.url));

export class DshWatchdog {
  constructor({ scriptPath = DEFAULT_SCRIPT, parentPid = process.pid, enabled = process.env.INLOE_DSH_WATCHDOG !== '0' } = {}) {
    this.scriptPath = scriptPath;
    this.parentPid = parentPid;
    this.enabled = enabled;
    this.child = null;
    this.tracked = new Set();
  }

  get active() {
    return Boolean(this.child?.connected);
  }

  #ensure() {
    if (!this.enabled || this.child) return;
    let child;
    try {
      child = spawn(process.execPath, [this.scriptPath, String(this.parentPid)], {
        detached: true,
        stdio: ['ignore', 'ignore', 'ignore', 'ipc'],
        // 看门狗只做 kill，不继承网关的模型密钥等环境
        env: { PATH: process.env.PATH ?? '/usr/bin:/bin' },
      });
    } catch {
      return;
    }
    child.on('error', () => {
      if (this.child === child) this.child = null;
    });
    child.on('exit', () => {
      if (this.child === child) this.child = null;
    });
    child.unref();
    child.channel?.unref?.();
    this.child = child;
  }

  track(pid) {
    if (!Number.isInteger(pid) || pid <= 0) return;
    this.#ensure();
    if (!this.child) return;
    this.tracked.add(pid);
    this.#send({ type: 'track', pid });
  }

  untrack(pid) {
    if (!this.tracked.delete(pid)) return;
    this.#send({ type: 'untrack', pid });
  }

  close() {
    const child = this.child;
    this.tracked.clear();
    this.child = null;
    if (!child?.connected) return;
    try {
      child.send({ type: 'shutdown' });
    } catch {
      /* 通道已关闭 */
    }
  }

  #send(msg) {
    const child = this.child;
    if (!child?.connected) return;
    try {
      child.send(msg, () => {});
    } catch {
      /* 通道已关闭 */
    }
  }
}

export default DshWatchdog;
