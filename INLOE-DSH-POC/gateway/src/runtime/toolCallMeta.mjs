/**
 * DSH tool/call 事件参数解析：仅从 skill 工具调用中提取被加载的技能名，用于使用观测。
 */
const SKILL_NAME_PATTERN = /^[a-z0-9][a-z0-9_-]{0,63}$/;

function parseArguments(raw) {
  if (raw && typeof raw === 'object') return raw;
  if (typeof raw !== 'string' || !raw.trim()) return null;
  try {
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? parsed : null;
  } catch {
    return null;
  }
}

export function skillNameFromToolCall(toolName, rawArguments) {
  if (toolName !== 'skill') return null;
  const args = parseArguments(rawArguments);
  const candidate = args?.name ?? args?.skillName;
  if (typeof candidate !== 'string') return null;
  const trimmed = candidate.trim();
  return SKILL_NAME_PATTERN.test(trimmed) ? trimmed : null;
}
