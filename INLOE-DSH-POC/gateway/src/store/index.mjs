import { MemoryTaskRepository } from './memory.mjs';
import { MySqlTaskRepository } from './mysql.mjs';

export function createTaskRepository({ mode = 'memory', env = process.env, now } = {}) {
  if (mode === 'mysql') return new MySqlTaskRepository({ env, now });
  if (mode === 'memory') return new MemoryTaskRepository({ now });
  throw new Error(`未知的任务仓储模式：${mode}`);
}

export { MemoryTaskRepository, MySqlTaskRepository };
