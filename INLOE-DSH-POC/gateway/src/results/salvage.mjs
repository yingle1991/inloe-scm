/**
 * 结果 JSON 抢救：模型长结果偶发少写对象闭合括号，DSH 在解析 tool 参数时直接报 MALFORMED_RESPONSE。
 * 报错文本自带完整参数原文（Received arguments: 之后），这里只做「定界符修复」并校验业务结构，
 * 不改动任何字段内容；修不出来就返回 null，由上层按原错误处理。
 */

const SECTIONS = ['qualifications', 'keyTerms', 'risks', 'clarifications'];
// 结果对象的一级字段：修复后必须与原文出现过的字段一一对应，避免“补括号补成合法 JSON 但整段被吞”
const RESULT_KEYS = [
  'status', 'summary', 'overview', 'qualifications', 'scoring',
  'keyTerms', 'risks', 'checklistFindings', 'clarifications', 'logicIssues', 'meta',
];

export function salvageSubmittedResult(message) {
  // DSH 有的版本把报错文本再转义一层，参数前会出现字面 \n；先还原再判断
  const text = String(message ?? '').replace(/\\n/g, '\n');
  const marker = text.indexOf('Received arguments:');
  if (marker < 0) return null;
  const args = text.slice(marker + 'Received arguments:'.length).trim();
  if (!args.startsWith('{')) return null;
  for (const repaired of repairCandidates(args)) {
    const value = repaired.value;
    const result = value?.result;
    if (!result || typeof result !== 'object' || Array.isArray(result)) continue;
    const hasSection =
      SECTIONS.some((key) => Array.isArray(result[key])) || (result.scoring && typeof result.scoring === 'object');
    if (!hasSection) continue;
    const expected = RESULT_KEYS.filter((key) => args.includes(`"${key}"`));
    const lost = expected.filter((key) => !(key in result));
    if (lost.length) continue;
    // 清单判定是核心产物：原文出现过条目（itemId）却修成空数组，视为修复失败
    if (args.includes('"itemId"') && !(result.checklistFindings?.length > 0)) continue;
    return {
      result,
      repairs: repaired.repairs,
      method: repaired.method,
      argsLength: args.length,
    };
  }
  return null;
}

function expectedClosers(source) {
  const stack = [];
  let inString = false;
  let escaped = false;
  for (const ch of source) {
    if (inString) {
      if (escaped) escaped = false;
      else if (ch === '\\') escaped = true;
      else if (ch === '"') inString = false;
      continue;
    }
    if (ch === '"') inString = true;
    else if (ch === '{' || ch === '[') stack.push(ch === '{' ? '}' : ']');
    else if (ch === '}' || ch === ']') {
      if (stack.pop() !== ch) return null;
    }
  }
  if (inString) return null;
  return stack.reverse().join('');
}

function* repairCandidates(text) {
  // 1) 整体按语法状态补全
  const loose = repairJsonLoose(text);
  if (loose) yield loose;
  // 2) 整体修不动时，按一级字段切块各自修复：损坏被限制在单段内
  const sections = repairJsonBySections(text);
  if (sections) yield sections;
  // 3) 最后回退到按报错位置补括号
  const positional = repairJsonByPosition(text);
  if (positional) yield positional;
}

const SECTION_FIELDS = {
  qualifications: 'requirement',
  keyTerms: 'term',
  risks: 'description',
  clarifications: 'question',
  checklistFindings: 'itemId',
  logicIssues: 'title',
};

function repairJsonBySections(args) {
  const pattern = new RegExp(`"(${RESULT_KEYS.join('|')})"\\s*:`, 'g');
  const marks = [];
  let match;
  while ((match = pattern.exec(args))) {
    marks.push({ key: match[1], keyStart: match.index, valStart: pattern.lastIndex });
  }
  if (!marks.length) return null;
  const result = {};
  let repairs = 0;
  for (let idx = 0; idx < marks.length; idx += 1) {
    const cur = marks[idx];
    const end = idx + 1 < marks.length ? marks[idx + 1].keyStart : args.length;
    let chunk = args.slice(cur.valStart, Math.max(cur.valStart, end)).trim();
    chunk = chunk.replace(/,\s*$/, '').trim();
    if (!chunk) continue;
    const parsed = repairSectionValue(cur.key, chunk);
    if (parsed === undefined) continue;
    result[cur.key] = parsed.value;
    repairs += parsed.repairs;
  }
  if (!Object.keys(result).length) return null;
  return { value: { taskId: '', result }, repairs, method: 'sections' };
}

function repairSectionValue(key, chunk) {
  if (key === 'scoring') {
    const wrapped = repairJsonLoose(`{"scoring":${chunk}}`);
    const scoring = wrapped?.value?.scoring;
    if (!scoring || typeof scoring !== 'object' || Array.isArray(scoring)) return undefined;
    if (Array.isArray(scoring.items)) {
      scoring.items = scoring.items.filter((it) => it && typeof it === 'object' && ('item' in it || 'maxScore' in it));
    }
    return { value: scoring, repairs: wrapped.repairs };
  }
  if (key === 'overview' || key === 'meta') {
    const wrapped = repairJsonLoose(`{"${key}":${chunk}}`);
    const value = wrapped?.value?.[key];
    if (!value || typeof value !== 'object' || Array.isArray(value)) return undefined;
    return { value, repairs: wrapped.repairs };
  }
  if (key === 'status' || key === 'summary') {
    const wrapped = repairJsonLoose(`{"${key}":${chunk}}`);
    if (!wrapped || typeof wrapped.value[key] !== 'string') return undefined;
    return { value: wrapped.value[key], repairs: wrapped.repairs };
  }
  if (key in SECTION_FIELDS) {
    const list = repairArrayValue(chunk);
    if (!list) return undefined;
    const field = SECTION_FIELDS[key];
    const filtered = list.filter((it) => it && typeof it === 'object' && typeof it[field] === 'string');
    if (key === 'checklistFindings') {
      const usable = filtered.filter((it) => typeof it.verdict === 'string' || typeof it.itemId === 'string');
      return usable.length ? { value: usable, repairs: 1 } : undefined;
    }
    return { value: filtered, repairs: 1 };
  }
  return undefined;
}

function repairArrayValue(chunk) {
  const whole = repairJsonLoose(`{"x":${chunk}}`);
  if (whole && Array.isArray(whole.value.x)) return whole.value.x;
  // 数组内单个元素损坏时，按顶层 {…} 边界逐个修复，坏元素丢弃
  const items = scanTopLevelObjects(chunk);
  if (!items.length) return null;
  const out = [];
  for (const item of items) {
    const repaired = repairJsonLoose(`{"x":${item}}`);
    const value = repaired?.value?.x;
    if (value && typeof value === 'object' && !Array.isArray(value)) out.push(value);
  }
  return out.length ? out : null;
}

function scanTopLevelObjects(chunk) {
  const items = [];
  let i = 0;
  while (i < chunk.length && chunk[i] !== '[') i += 1;
  i += 1;
  let depth = 0;
  let start = -1;
  let inString = false;
  let escaped = false;
  for (; i < chunk.length; i += 1) {
    const ch = chunk[i];
    if (inString) {
      if (escaped) escaped = false;
      else if (ch === '\\') escaped = true;
      else if (ch === '"') inString = false;
      continue;
    }
    if (ch === '"') {
      inString = true;
    } else if (ch === '{') {
      if (depth === 0) start = i;
      depth += 1;
    } else if (ch === '}') {
      depth -= 1;
      if (depth === 0 && start >= 0) {
        items.push(chunk.slice(start, i + 1));
        start = -1;
      }
    } else if (ch === ']' && depth === 0) {
      break;
    }
  }
  return items;
}

function repairJsonLoose(text) {
  const stack = [];
  const out = [];
  let i = 0;
  let repairs = 0;
  const top = () => stack[stack.length - 1];
  const push = (type) => stack.push({ type, state: type === 'obj' ? 'key' : 'value' });
  const markDone = () => {
    const f = top();
    if (f) f.state = 'after';
  };
  const closeFrame = () => {
    // 尾逗号在 JSON 里非法：闭合前先去掉，避免把已发出的逗号留在容器内
    for (let j = out.length - 1; j >= 0; j -= 1) {
      if (/\s/.test(out[j])) continue;
      if (out[j] === ',') {
        out.splice(j, 1);
        repairs += 1;
      }
      break;
    }
    const f = stack.pop();
    out.push(f.type === 'obj' ? '}' : ']');
    markDone();
  };
  const skipWs = () => {
    while (i < text.length && /\s/.test(text[i])) {
      out.push(text[i]);
      i += 1;
    }
  };
  const readString = () => {
    const start = i;
    i += 1;
    while (i < text.length) {
      if (text[i] === '\\') {
        i += 2;
        continue;
      }
      if (text[i] === '"') {
        i += 1;
        return text.slice(start, i);
      }
      i += 1;
    }
    return null;
  };
  const readLiteral = () => {
    const m = /^(?:true|false|null|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)/.exec(text.slice(i));
    if (!m) return null;
    i += m[0].length;
    return m[0];
  };

  // 逐 token 重放；每处修正只做最小补全，循环重处理当前字符
  for (let guard = 0; i < text.length && guard < text.length * 8; guard += 1) {
    const ch = text[i];
    if (/\s/.test(ch)) {
      skipWs();
      continue;
    }
    const f = top();
    if (ch === '{') {
      if (!f) {
        out.push('{');
        push('obj');
        i += 1;
        continue;
      }
      if (f.type === 'obj' && f.state === 'key') {
        // 对象里等键却遇到 {：上一层对象漏闭合
        closeFrame();
        repairs += 1;
        continue;
      }
      if (f.state === 'after') {
        out.push(',');
        repairs += 1;
      } else if (f.type === 'obj' && f.state === 'value') {
        // 值槽位直接开对象，合法
      }
      out.push('{');
      push('obj');
      i += 1;
      continue;
    }
    if (ch === '"') {
      const str = readString();
      if (str === null) return null;
      if (f && f.type === 'obj' && f.state === 'key') {
        // 一级字段出现在更深的层级：说明上一层容器漏闭合，先回到 result 层
        const key = str.slice(1, -1);
        if (RESULT_KEYS.includes(key) && stack.length > 2) {
          while (stack.length > 2) {
            closeFrame();
            repairs += 1;
          }
        }
        const nf = top();
        // 回退层级时可能吃掉了原本属于本层的逗号，这里按需补回
        if (nf && nf.state === 'after') {
          out.push(',');
          repairs += 1;
        }
        out.push(str);
        if (nf && nf.type === 'obj') nf.state = 'colon';
        continue;
      }
      if (f && f.state === 'after') {
        out.push(',');
        repairs += 1;
      }
      out.push(str);
      markDone();
      continue;
    }
    if (ch === '[') {
      if (!f) {
        out.push('[');
        push('arr');
        i += 1;
        continue;
      }
      if (f.type === 'obj' && f.state === 'key') {
        closeFrame();
        repairs += 1;
        continue;
      }
      if (f.state === 'after') {
        out.push(',');
        repairs += 1;
      }
      out.push('[');
      push('arr');
      i += 1;
      continue;
    }
    if (ch === ']') {
      if (!f) {
        i += 1;
        continue;
      }
      if (f.type === 'arr') {
        closeFrame();
        i += 1;
        continue;
      }
      // 当前在对象里遇到 ]：先把对象闭合，再由上层处理
      closeFrame();
      repairs += 1;
      continue;
    }
    if (ch === '}') {
      if (!f) {
        i += 1;
        continue;
      }
      if (f.type === 'arr') {
        closeFrame();
        repairs += 1;
        continue;
      }
      closeFrame();
      i += 1;
      continue;
    }
    if (ch === ':') {
      if (f && f.type === 'obj' && (f.state === 'colon' || f.state === 'key')) {
        out.push(':');
        f.state = 'value';
      } else {
        repairs += 1;
      }
      i += 1;
      continue;
    }
    if (ch === ',') {
      if (!f) {
        i += 1;
        continue;
      }
      if (f.state === 'key' || f.state === 'value') {
        // 重复逗号或值缺失，直接跳过
        repairs += 1;
        i += 1;
        continue;
      }
      out.push(',');
      f.state = f.type === 'obj' ? 'key' : 'value';
      i += 1;
      continue;
    }
    const lit = readLiteral();
    if (lit === null) {
      // 无法识别的字符，丢弃
      repairs += 1;
      i += 1;
      continue;
    }
    if (f && f.type === 'obj' && f.state === 'key') {
      // 键位置出现字面量：补一个占位键不可取，直接跳过
      repairs += 1;
      continue;
    }
    if (f && f.state === 'after') {
      out.push(',');
      repairs += 1;
    }
    out.push(lit);
    markDone();
  }
  while (stack.length) {
    closeFrame();
    repairs += 1;
  }
  try {
    return { value: JSON.parse(out.join('')), repairs, method: 'loose' };
  } catch {
    return null;
  }
}

function repairJsonByPosition(text) {
  let source = text;
  let repairs = 0;
  for (let attempt = 0; attempt < 300; attempt += 1) {
    try {
      return { value: JSON.parse(source), repairs, method: repairs ? 'repair' : 'direct' };
    } catch (err) {
      const message = String(err?.message ?? '');
      if (/Unexpected end of JSON input/i.test(message)) {
        const closers = expectedClosers(source);
        if (!closers) return null;
        source += closers;
        repairs += closers.length;
        continue;
      }
      const after = /Unexpected non-whitespace character after JSON at position (\d+)/i.exec(message);
      if (after) {
        source = source.slice(0, Number(after[1]));
        continue;
      }
      const posMatch = /position (\d+)/i.exec(message);
      if (!posMatch) return null;
      const pos = Number(posMatch[1]);
      // V8 对“未闭合对象”可能报在结尾位置而非 Unexpected end
      if (pos >= source.length) {
        const closers = expectedClosers(source);
        if (!closers) return null;
        source += closers;
        repairs += closers.length;
        continue;
      }
      if (!(pos >= 0 && pos <= source.length)) return null;
      const prevNonSpace = (from) => {
        let i = from;
        while (i >= 0 && /\s/.test(source[i])) i -= 1;
        return i;
      };
      if (source[pos] === '{' || source[pos] === '[') {
        // 形如 {...}, { 缺了上一个元素对象的 }：在逗号前补 } 或 ]
        const comma = prevNonSpace(pos - 1);
        if (source[comma] !== ',') return null;
        const insert = source[pos] === '{' ? '}' : ']';
        source = source.slice(0, comma) + insert + source.slice(comma);
        repairs += 1;
        continue;
      }
      if (source[pos] === '"') {
        // 形如 {...} "key": 缺了元素间逗号
        const close = prevNonSpace(pos - 1);
        if (source[close] !== '}') return null;
        source = source.slice(0, close + 1) + ',' + source.slice(close + 1);
        repairs += 1;
        continue;
      }
      if (source[pos] === ']' || source[pos] === '}') {
        // 形如 {..."}], " 最后一个元素没闭合就结束了数组/对象
        const close = prevNonSpace(pos - 1);
        if (source[close] !== '}' && source[close] !== '"' && source[close] !== ']') return null;
        source = source.slice(0, pos) + '}' + source.slice(pos);
        repairs += 1;
        continue;
      }
      return null;
    }
  }
  return null;
}
