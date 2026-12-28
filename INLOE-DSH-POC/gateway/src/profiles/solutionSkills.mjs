/**
 * 数字员工 Skills：内置默认值 + 租户维护覆盖层 → DSH 可调用 SKILL.md。
 * 覆盖行业方案（family=solution）与招采问数（bid-ask）；内置技能保留不可删除，
 * 维护功能只保存覆盖层（编辑/停用/恢复默认）和自定义技能。
 */
import { mkdir, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { DSH_SKILL_NAME_PATTERN, solutionProfile } from './solutions.mjs';
import { bidAskSkillProfile } from './bidAskProfile.mjs';
import { appBuilderSkillProfile, isAppBuilderProfile } from './appBuilderProfile.mjs';

export const CUSTOM_SKILL_ID_PATTERN = /^[a-z0-9][a-z0-9_-]{1,63}$/;
const MAX_INSTRUCTIONS_CHARS = 60_000;

function schemaLines(schema, title) {
  const props = schema && typeof schema === 'object' && schema.properties && typeof schema.properties === 'object'
    ? schema.properties
    : null;
  if (!props) return [];
  const required = new Set(Array.isArray(schema.required) ? schema.required : []);
  const lines = [`## ${title}`];
  for (const [key, meta] of Object.entries(props)) {
    if (!meta || typeof meta !== 'object') continue;
    const type = typeof meta.type === 'string' ? meta.type : 'any';
    const desc = typeof meta.description === 'string' ? `：${meta.description}` : '';
    lines.push(`- ${key}（${type}${required.has(key) ? '，必填' : ''}）${desc}`);
  }
  return lines;
}

/** 内置技能默认正文：把原 JSON 的说明、入参/出参、示例与失败提示整理成 SKILL.md 正文。 */
export function defaultSkillInstructions(skill) {
  const parts = [`# ${skill.name}`, '', skill.description || '按本技能的方法处理用户问题。'];
  const inputLines = schemaLines(skill.inputSchema, '输入要求');
  if (inputLines.length) parts.push('', ...inputLines);
  const outputLines = schemaLines(skill.outputSchema, '输出要求');
  if (outputLines.length) parts.push('', ...outputLines);
  if (skill.exampleInput != null || skill.exampleOutput != null) {
    parts.push('', '## 示例');
    if (skill.exampleInput != null) {
      parts.push('输入示例：', '```json', JSON.stringify(skill.exampleInput, null, 2), '```');
    }
    if (skill.exampleOutput != null) {
      parts.push('输出示例：', '```json', JSON.stringify(skill.exampleOutput, null, 2), '```');
    }
  }
  if (skill.failureMessage) parts.push('', '## 信息不足时', skill.failureMessage);
  parts.push('', '## 使用约束', '- 回答必须结合本方案知识库与用户材料；没有依据时说明信息不足，不得编造政策编号、合同事实或审批结论。');
  parts.push('- 最终结果仍通过 inloe_result_submit 按结果信封提交。');
  return parts.join('\n');
}

function trimString(value, max) {
  return typeof value === 'string' ? value.trim().slice(0, max) : '';
}

export function mergeSolutionSkills(defaultSkills, overrides = []) {
  const byId = new Map((overrides ?? []).map((row) => [row.skillId, row]));
  const merged = (defaultSkills ?? []).map((skill) => {
    const override = byId.get(skill.skillId);
    byId.delete(skill.skillId);
    return {
      skillId: skill.skillId,
      dshName: skill.dshName,
      name: override?.name ?? skill.name,
      description: override?.description ?? skill.description,
      instructions: override?.instructions ?? skill.instructions ?? defaultSkillInstructions(skill),
      enabled: override ? Boolean(override.enabled) : true,
      builtin: true,
      customized: Boolean(override),
      failureMessage: skill.failureMessage ?? '',
      updatedBy: override?.updatedBy ?? null,
      updatedAt: override?.updatedAt ?? null,
    };
  });
  for (const row of byId.values()) {
    if (row.builtin) continue;
    merged.push({
      skillId: row.skillId,
      dshName: row.dshName,
      name: row.name,
      description: row.description,
      instructions: row.instructions || '',
      enabled: Boolean(row.enabled),
      builtin: false,
      customized: false,
      failureMessage: row.failureMessage ?? '',
      updatedBy: row.updatedBy ?? null,
      updatedAt: row.updatedAt ?? null,
    });
  }
  return merged;
}

/** 结果信封 frontmatter：name/description 用合法 YAML 双引号标量，正文支持 Markdown。 */
export function renderSkillMarkdown(skill) {
  const description = String(skill.description ?? '').replace(/\s+/g, ' ').trim();
  const body = (skill.instructions && skill.instructions.trim())
    || String(skill.description ?? skill.name ?? '').trim();
  return [
    '---',
    `name: ${skill.dshName}`,
    `description: ${JSON.stringify(description)}`,
    '---',
    '',
    body.trim(),
    '',
  ].join('\n');
}

export function normalizeSkillDraft(input, existing = null) {
  const base = existing ?? {
    dshName: '',
    name: '',
    description: '',
    instructions: '',
    enabled: true,
  };
  const dshName = input.dshName == null ? base.dshName : trimString(input.dshName, 64);
  if (!DSH_SKILL_NAME_PATTERN.test(dshName)) {
    return { error: '调用名 dshName 只能由小写字母、数字和单个连字符组成（如 expense-classification）' };
  }
  const name = input.name == null ? base.name : trimString(input.name, 128);
  if (!name) return { error: '技能名称不能为空' };
  const description = input.description == null ? base.description : trimString(input.description, 1000);
  if (!description) return { error: '技能说明不能为空' };
  const instructions = input.instructions == null ? base.instructions : String(input.instructions);
  if (instructions.length > MAX_INSTRUCTIONS_CHARS) {
    return { error: `技能指令不能超过 ${MAX_INSTRUCTIONS_CHARS} 字符` };
  }
  return {
    value: {
      dshName,
      name,
      description,
      instructions,
      enabled: input.enabled == null ? Boolean(base.enabled) : Boolean(input.enabled),
    },
  };
}

export function toPublicSkill(skill) {
  return {
    skillId: skill.skillId,
    dshName: skill.dshName,
    name: skill.name,
    description: skill.description,
    instructions: skill.instructions,
    enabled: Boolean(skill.enabled),
    builtin: Boolean(skill.builtin),
    customized: Boolean(skill.customized),
    failureMessage: skill.failureMessage ?? '',
    updatedBy: skill.updatedBy ?? null,
    updatedAt: skill.updatedAt ?? null,
  };
}

/** 支持 Skill 维护的数字员工：行业方案（sol-*）与招采问数（bid-ask）。 */
export function skillProfileFor(agentProfile) {
  const solution = solutionProfile(agentProfile);
  if (solution) return solution;
  if (agentProfile === 'bid-ask') return bidAskSkillProfile();
  if (isAppBuilderProfile(agentProfile)) return appBuilderSkillProfile();
  return null;
}

export function applyOverridesToProfiles(profiles, overrides) {
  const byTemplate = new Map();
  for (const row of overrides ?? []) {
    if (!byTemplate.has(row.templateId)) byTemplate.set(row.templateId, []);
    byTemplate.get(row.templateId).push(row);
  }
  return profiles.map((profile) => {
    const template = skillProfileFor(profile.agentProfile);
    if (!template) return profile;
    const merged = mergeSolutionSkills(template.skills, byTemplate.get(template.templateId) ?? []);
    return {
      ...profile,
      skills: merged.map(({ skillId, dshName, name, description, enabled, builtin, customized }) => ({
        skillId,
        dshName,
        name,
        description,
        enabled,
        builtin,
        customized,
      })),
    };
  });
}

/** 把启用中的技能写成 DSH filesystem provider 可发现的 <root>/<dshName>/SKILL.md。 */
export async function renderSolutionSkillDir({ root, skills }) {
  const active = (skills ?? []).filter((skill) => skill.enabled && DSH_SKILL_NAME_PATTERN.test(skill.dshName));
  await rm(root, { recursive: true, force: true });
  await mkdir(root, { recursive: true });
  for (const skill of active) {
    const dir = path.join(root, skill.dshName);
    await mkdir(dir, { recursive: true });
    await writeFile(path.join(dir, 'SKILL.md'), renderSkillMarkdown(skill), 'utf8');
  }
  return active;
}
