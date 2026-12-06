/**
 * 启动时孤儿 DSH 进程清扫。
 *
 * 判定：命令行为 DSH 入口、ppid=1（已 reparent）、且环境里记录了网关 owner pid，
 * 而 owner 已不存在 —— 即上一个网关实例被 SIGKILL 后遗留的 OS 子进程。
 * owner 仍存活的进程不动（同一主机可能跑着第二个网关实例）。
 */
import { execFile } from 'node:child_process';
import { readFile } from 'node:fs/promises';
import { promisify } from 'node:util';

const execFileAsync = promisify(execFile);

export const OWNER_PID_ENV = 'INLOE_GW_OWNER_PID';
export const OWNER_INSTANCE_ENV = 'INLOE_GW_OWNER_INSTANCE';

export function ownerEnv(pid = process.pid) {
  return {
    [OWNER_PID_ENV]: String(pid),
    [OWNER_INSTANCE_ENV]: process.env.INLOE_INSTANCE_ID ?? '',
  };
}

export function isProcessAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (err) {
    // EPERM：进程存在但属于其他用户
    return err.code === 'EPERM';
  }
}

export async function readProcessEnv(pid, platform = process.platform) {
  if (platform === 'linux') {
    try {
      const raw = await readFile(`/proc/${pid}/environ`, 'utf8');
      return raw.split('\0').filter(Boolean);
    } catch {
      return null;
    }
  }
  try {
    const { stdout } = await execFileAsync('ps', ['eww', '-p', String(pid)], {
      timeout: 3000,
      maxBuffer: 4 * 1024 * 1024,
    });
    return stdout.split(/\s+/).filter(Boolean);
  } catch {
    return null;
  }
}

export function isDshCommand(command, { dshBin = null } = {}) {
  if (!command) return false;
  if (dshBin && command.includes(dshBin)) return true;
  if (command.includes('--profile sdk')) return true;
  return /@deepseek-ai[/\\]dsh[/\\]lib[/\\]bin\.js/.test(command);
}

function parsePsLine(line) {
  const match = line.trim().match(/^(\d+)\s+(\d+)\s+(.*)$/);
  if (!match) return null;
  return { pid: Number(match[1]), ppid: Number(match[2]), command: match[3] };
}

export async function listProcesses() {
  const { stdout } = await execFileAsync('ps', ['-eo', 'pid=,ppid=,command='], {
    timeout: 5000,
    maxBuffer: 16 * 1024 * 1024,
  });
  return stdout.split('\n').map(parsePsLine).filter(Boolean);
}

export async function reapOrphanDshProcesses({
  dshBin = null,
  platform = process.platform,
  dryRun = false,
  log = () => {},
} = {}) {
  let processes;
  try {
    processes = await listProcesses();
  } catch (err) {
    return { scanned: 0, matched: 0, reaped: [], kept: [], error: err.code ?? err.message };
  }

  const candidates = processes.filter(
    (p) => p.pid !== process.pid && p.ppid === 1 && isDshCommand(p.command, { dshBin }),
  );

  const reaped = [];
  const kept = [];
  for (const proc of candidates) {
    const env = await readProcessEnv(proc.pid, platform);
    if (!env) {
      kept.push({ pid: proc.pid, reason: 'env-unreadable' });
      continue;
    }
    const marker = env.find((item) => item.startsWith(`${OWNER_PID_ENV}=`));
    const ownerPid = marker ? Number(marker.slice(OWNER_PID_ENV.length + 1)) : NaN;
    if (Number.isInteger(ownerPid) && ownerPid > 0 && isProcessAlive(ownerPid)) {
      kept.push({ pid: proc.pid, reason: 'owner-alive', ownerPid });
      continue;
    }
    if (dryRun) {
      reaped.push(proc.pid);
      continue;
    }
    try {
      process.kill(proc.pid, 'SIGKILL');
      reaped.push(proc.pid);
      log(`[orphan-reaper] killed dsh pid=${proc.pid} owner=${Number.isFinite(ownerPid) ? ownerPid : 'unknown'}`);
    } catch (err) {
      kept.push({ pid: proc.pid, reason: err.code ?? err.message });
    }
  }

  return { scanned: processes.length, matched: candidates.length, reaped, kept };
}
