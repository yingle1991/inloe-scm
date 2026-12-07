/**
 * 孤儿看门狗子进程（由 DshWatchdog 以 detached + IPC 方式拉起）。
 *
 * 网关被 SIGKILL 时来不及走 terminate 链路，DSH 子进程会被 reparent 到 init 常驻。
 * 这里只做一件事：网关进程消失（IPC 断开或 ppid 变化）时，SIGKILL 所有登记过、
 * 尚未退出的 DSH 子进程。
 *
 * 协议：{ type: 'track'|'untrack', pid } / { type: 'shutdown' }
 */
const parentPid = Number(process.argv[2] ?? 0);
const pids = new Set();
let reaped = false;

function reap() {
  if (reaped) return;
  reaped = true;
  for (const pid of pids) {
    try {
      process.kill(pid, 'SIGKILL');
    } catch {
      /* 已退出或无权限 */
    }
  }
  pids.clear();
  process.exit(0);
}

process.on('message', (msg) => {
  if (!msg || typeof msg !== 'object') return;
  if (msg.type === 'track' && Number.isInteger(msg.pid) && msg.pid > 0) {
    pids.add(msg.pid);
  } else if (msg.type === 'untrack') {
    pids.delete(msg.pid);
  } else if (msg.type === 'shutdown') {
    pids.clear();
    process.exit(0);
  }
});

process.on('disconnect', reap);

// IPC 正常时 ppid 保持为网关；网关消失后 ppid 变化（或容器内变为其它 subreaper）。
// 注意：容器里网关自身是 PID 1，此时 ppid===parentPid===1 是正常状态，
// 不能把 ppid===1 当作父进程已死——那种情况一律由 IPC disconnect 兜底。
setInterval(() => {
  if (process.ppid !== parentPid) reap();
}, 1000).unref?.();
