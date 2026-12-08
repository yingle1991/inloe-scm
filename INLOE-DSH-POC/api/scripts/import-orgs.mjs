#!/usr/bin/env node
/**
 * 组织架构初始化：把组织 CSV / OA 组织树 xlsx 导入 sys_org，统一挂到租户根组织下。
 *
 * 支持两种来源：
 *   - CSV（集团导出）：组织编码,部门名称,组织全称,上级组织编码,上级组织名称,所属公司编码,所属公司名称
 *     UTF-8 / GB18030 自动识别；部门行之外会补全上级单位与所属公司节点；上级编码 BBMG 归到根组织。
 *   - XLSX（OA 组织部门树）：标题,组织编号,部门名称,部门编号
 *     只初始化组织节点（部门名称为空的行），部门行跳过；层级取自“标题”路径。
 *
 * org_id 由 租户+组织编码 哈希生成，可重复执行。--clean 会先删除根组织下编码为数字的旧节点
 * （以及这些节点上的例外授权），用于把上一版部门数据换成组织层版本。
 *
 * 用法（默认只预览）：
 *   node scripts/import-orgs.mjs --file ~/Downloads/orgs.csv
 *   node scripts/import-orgs.mjs --file ~/Downloads/组织部门树.xlsx --apply \
 *     --container inloe-test-mysql-1 --db inloe --user root
 *   密码从 MYSQL_PASSWORD 或 MYSQL_ROOT_PASSWORD 读取，仅经 MYSQL_PWD 传给客户端。
 */
import fs from 'node:fs';
import zlib from 'node:zlib';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';

const opts = parseArgs(process.argv.slice(2));
if (!opts.file) {
    console.error('用法：node scripts/import-orgs.mjs --file <csv|xlsx> [--tenant tenant_001] [--apply]');
    process.exit(2);
}
const tenantId = opts.tenant || process.env.INLOE_TENANT || 'tenant_001';
const rootId = opts['root-id'] || rootOrgId(tenantId);
const rootPath = `/${rootId}/`;
let nodesById = new Map();
const buffer = fs.readFileSync(opts.file);
const isXlsx = buffer.length > 4 && buffer.readUInt32LE(0) === 0x04034b50
    || /\.xlsx$/i.test(opts.file);

const source = isXlsx ? parseXlsx(buffer) : parseCsv(buffer);
if (source.rows.length === 0) {
    console.error('文件中没有有效组织行');
    process.exit(1);
}

const built = isXlsx ? buildFromPaths(source.rows) : buildFromCsv(source.rows);
const nodes = built.nodes;
nodesById = nodes;
for (const node of nodes.values()) {
    resolvePath(node, new Set());
}

const sql = buildSql([...nodes.values()]);
const duplicates = findDuplicateSiblings([...nodes.values()]);
console.log(`来源 ${isXlsx ? 'xlsx（仅组织节点）' : 'csv（部门+补全上级/公司）'}`);
console.log(`租户 ${tenantId} 根组织 ${rootId}`);
if (isXlsx) {
    console.log(`组织节点 ${nodes.size} 个，跳过部门行 ${source.skippedDepartments} 条`);
} else {
    console.log(`组织节点 ${nodes.size} 个：部门 ${countKind(nodes, 'DEPT')}，`
        + `上级单位 ${countKind(nodes, 'UNIT')}，所属公司 ${countKind(nodes, 'COMPANY')}`);
}
if (duplicates.length > 0) {
    console.log(`同名同级 ${duplicates.length} 组（按编码保留，均导入）：`);
    for (const dup of duplicates) console.log(`  - ${dup}`);
}

if (!opts.apply) {
    if (opts['print-sql']) process.stdout.write(sql);
    else console.log('预览模式，未写库；加 --apply 执行（可加 --print-sql 查看 SQL）。');
    process.exit(0);
}

const container = opts.container || 'inloe-test-mysql-1';
const db = opts.db || 'inloe';
const user = opts.user || 'root';
const password = process.env.MYSQL_PASSWORD || process.env.MYSQL_ROOT_PASSWORD;
if (!password) {
    console.error('缺少 MYSQL_PASSWORD / MYSQL_ROOT_PASSWORD，无法写库');
    process.exit(2);
}
execFileSync('docker', [
    'exec', '-i', '-e', `MYSQL_PWD=${password}`, container,
    'mysql', `-u${user}`, db,
], { input: sql, stdio: ['pipe', 'inherit', 'inherit'] });
console.log('导入完成（重复执行会更新名称/上级/路径，不会新增重复组织）');

function parseArgs(argv) {
    const out = {};
    for (let i = 0; i < argv.length; i++) {
        const arg = argv[i];
        if (!arg.startsWith('--')) continue;
        const key = arg.slice(2);
        if (key === 'apply' || key === 'print-sql' || key === 'clean') out[key] = true;
        else out[key] = argv[++i];
    }
    return out;
}

function rootOrgId(tenant) {
    return 'org_' + createHash('sha256').update(String(tenant), 'utf8').digest('hex').slice(0, 22);
}

function orgId(tenant, code) {
    return 'org_' + createHash('sha256').update(`${tenant}|${code}`, 'utf8').digest('hex').slice(0, 22);
}

function parseCsv(buffer) {
    let content;
    try {
        content = new TextDecoder('utf-8', { fatal: true }).decode(buffer);
    } catch {
        content = new TextDecoder('gb18030').decode(buffer);
    }
    const lines = content.replace(/^\uFEFF/, '').split(/\r?\n/).filter((line) => line.trim());
    const header = splitCsvLine(lines[0]).map((name) => name.trim());
    const rows = lines.slice(1).map((line) => {
        const cells = splitCsvLine(line);
        const row = {};
        header.forEach((name, index) => {
            row[name] = (cells[index] || '').trim();
        });
        return row;
    }).filter((row) => text(row['组织编码']) && text(row['部门名称']));
    return { rows, skippedDepartments: 0 };
}

function parseXlsx(buffer) {
    const xml = readZipEntry(buffer, 'xl/worksheets/sheet1.xml').toString('utf8');
    const rows = [];
    const rowPattern = /<row[^>]*>([\s\S]*?)<\/row>/g;
    let rowMatch;
    while ((rowMatch = rowPattern.exec(xml))) {
        const cells = {};
        const cellPattern = /<c r="([A-Z]+)\d+"[^>]*>([\s\S]*?)<\/c>/g;
        let cellMatch;
        while ((cellMatch = cellPattern.exec(rowMatch[1]))) {
            const textNode = /<t[^>]*>([\s\S]*?)<\/t>/.exec(cellMatch[2]);
            cells[cellMatch[1]] = textNode ? decodeXml(textNode[1]).trim() : '';
        }
        rows.push(cells);
    }
    rows.shift();
    const orgs = [];
    let skippedDepartments = 0;
    for (const row of rows) {
        const path = text(row.A);
        const code = text(row.B);
        if (!path || !code) continue;
        if (text(row.C)) {
            skippedDepartments++;
            continue;
        }
        orgs.push({ path, code, name: path.split('/').pop().trim() });
    }
    return { rows: orgs, skippedDepartments };
}

function buildFromCsv(rows) {
    const nodes = new Map();
    let seq = 1;
    const ensureNode = (code, name, kind) => {
        let node = nodes.get(code);
        if (!node) {
            node = { code, name, kind, sortNo: seq++ * 10, parentId: rootId, companyCode: null };
            nodes.set(code, node);
        } else if (kind === 'COMPANY') {
            node.kind = 'COMPANY';
            node.name = name || node.name;
        }
        return node;
    };
    for (const row of rows) {
        ensureNode(text(row['组织编码']), text(row['部门名称']), 'DEPT');
    }
    for (const row of rows) {
        const code = text(row['组织编码']);
        const companyCode = text(row['所属公司编码']);
        if (!companyCode) continue;
        if (companyCode === code) {
            nodes.get(code).kind = 'COMPANY';
            continue;
        }
        const company = ensureNode(companyCode, text(row['所属公司名称']), 'COMPANY');
        company.companyCode = companyCode;
    }
    for (const row of rows) {
        const parentCode = text(row['上级组织编码']);
        if (!parentCode || parentCode === 'BBMG') continue;
        if (!nodes.has(parentCode)) {
            const parent = ensureNode(parentCode, text(row['上级组织名称']), 'UNIT');
            parent.companyCode = text(row['所属公司编码']) || null;
        }
    }
    for (const row of rows) {
        const code = text(row['组织编码']);
        const node = nodes.get(code);
        const parentCode = text(row['上级组织编码']);
        const companyCode = text(row['所属公司编码']);
        if (node.kind === 'COMPANY') {
            node.parentId = rootId;
        } else if (parentCode && parentCode !== 'BBMG' && parentCode !== code && nodes.has(parentCode)) {
            node.parentId = parentCode;
        } else if (companyCode && companyCode !== code && nodes.has(companyCode)) {
            node.parentId = companyCode;
        } else {
            node.parentId = rootId;
        }
    }
    for (const node of nodes.values()) {
        if (node.kind !== 'UNIT') continue;
        const company = node.companyCode && node.companyCode !== node.code ? nodes.get(node.companyCode) : null;
        node.parentId = company ? company.code : rootId;
    }
    return { nodes };
}

function buildFromPaths(rows) {
    const nodes = new Map();
    const byPath = new Map();
    let seq = 1;
    for (const item of rows) {
        if (item.path === '金隅集团' || item.path === '金隅集团/集团总部') {
            byPath.set(item.path, rootId);
            continue;
        }
        let code = item.code;
        for (let n = 2; nodes.has(code); n++) code = `${item.code}-${n}`;
        nodes.set(code, { code, name: item.name, kind: 'ORG', sortNo: seq++ * 10, parentId: rootId });
        byPath.set(item.path, code);
    }
    for (const [path, code] of byPath) {
        if (code === rootId) continue;
        const cut = path.lastIndexOf('/');
        const parent = byPath.get(cut < 0 ? '' : path.slice(0, cut));
        if (!parent) console.warn(`警告：${path} 的上级不在文件中，挂到根组织`);
        nodes.get(code).parentId = parent || rootId;
    }
    return { nodes };
}

function splitCsvLine(line) {
    const cells = [];
    let cell = '';
    let quoted = false;
    for (let i = 0; i < line.length; i++) {
        const ch = line[i];
        if (quoted) {
            if (ch === '"' && line[i + 1] === '"') {
                cell += '"';
                i++;
            } else if (ch === '"') {
                quoted = false;
            } else {
                cell += ch;
            }
        } else if (ch === '"') {
            quoted = true;
        } else if (ch === ',') {
            cells.push(cell);
            cell = '';
        } else {
            cell += ch;
        }
    }
    cells.push(cell);
    return cells;
}

function readZipEntry(buffer, name) {
    let eocd = -1;
    for (let i = buffer.length - 22; i >= Math.max(0, buffer.length - 66000); i--) {
        if (buffer.readUInt32LE(i) === 0x06054b50) {
            eocd = i;
            break;
        }
    }
    if (eocd < 0) throw new Error('xlsx 不是有效的 zip 文件');
    const entries = buffer.readUInt16LE(eocd + 10);
    let pointer = buffer.readUInt32LE(eocd + 16);
    for (let i = 0; i < entries; i++) {
        if (buffer.readUInt32LE(pointer) !== 0x02014b50) throw new Error('zip 中央目录损坏');
        const method = buffer.readUInt16LE(pointer + 10);
        const compressedSize = buffer.readUInt32LE(pointer + 20);
        const nameLength = buffer.readUInt16LE(pointer + 28);
        const extraLength = buffer.readUInt16LE(pointer + 30);
        const commentLength = buffer.readUInt16LE(pointer + 32);
        const localOffset = buffer.readUInt32LE(pointer + 42);
        const entryName = buffer.toString('utf8', pointer + 46, pointer + 46 + nameLength);
        if (entryName === name) {
            const localNameLength = buffer.readUInt16LE(localOffset + 26);
            const localExtraLength = buffer.readUInt16LE(localOffset + 28);
            const start = localOffset + 30 + localNameLength + localExtraLength;
            const raw = buffer.subarray(start, start + compressedSize);
            return method === 0 ? raw : zlib.inflateRawSync(raw);
        }
        pointer += 46 + nameLength + extraLength + commentLength;
    }
    throw new Error(`xlsx 中找不到 ${name}`);
}

function decodeXml(value) {
    return value
        .replace(/&#x([0-9a-f]+);/gi, (_, hex) => String.fromCodePoint(parseInt(hex, 16)))
        .replace(/&#(\d+);/g, (_, dec) => String.fromCodePoint(Number(dec)))
        .replace(/&lt;/g, '<')
        .replace(/&gt;/g, '>')
        .replace(/&quot;/g, '"')
        .replace(/&apos;/g, "'")
        .replace(/&amp;/g, '&');
}

function text(value) {
    return (value || '').trim();
}

function resolvePath(node, stack) {
    if (node.path) return node.path;
    if (stack.has(node.code)) {
        console.warn(`警告：组织 ${node.code} 上级成环，挂到根组织`);
        node.parentId = rootId;
    }
    stack.add(node.code);
    const parentPath = node.parentId === rootId ? rootPath : resolvePath(nodesById.get(node.parentId), stack);
    stack.delete(node.code);
    node.path = parentPath + orgId(tenantId, node.code) + '/';
    node.depth = node.path.split('/').filter(Boolean).length;
    return node.path;
}

function countKind(nodes, kind) {
    return [...nodes.values()].filter((node) => node.kind === kind).length;
}

function findDuplicateSiblings(list) {
    const seen = new Map();
    const duplicates = [];
    for (const node of list) {
        const key = `${node.parentId}|${node.name}`;
        if (seen.has(key)) duplicates.push(`${node.name}（${seen.get(key)} / ${node.code}）`);
        else seen.set(key, node.code);
    }
    return duplicates;
}

function buildSql(list) {
    const lines = [
        'SET NAMES utf8mb4;',
        'START TRANSACTION;',
    ];
    if (opts.clean) {
        lines.push(
            `DELETE g FROM sys_user_org_grant g JOIN sys_org o ON g.org_id = o.org_id
WHERE o.tenant_id = '${sqlText(tenantId)}' AND o.code REGEXP '^[0-9]' AND o.path LIKE '${rootPath}%';`,
            `DELETE FROM sys_org
WHERE tenant_id = '${sqlText(tenantId)}' AND code REGEXP '^[0-9]' AND path LIKE '${rootPath}%';`,
        );
    }
    lines.push(`INSERT IGNORE INTO sys_org (org_id, tenant_id, parent_id, code, name, path, depth, sort_no, status)
VALUES ('${rootId}', '${sqlText(tenantId)}', NULL, 'ROOT', '集团总部', '${rootPath}', 1, 0, 'ACTIVE');`);
    const sorted = list.sort((a, b) => a.depth - b.depth || a.sortNo - b.sortNo);
    for (const node of sorted) {
        const parentOrgId = node.parentId == null || node.parentId === rootId
            ? rootId
            : orgId(tenantId, node.parentId);
        lines.push(
            `INSERT INTO sys_org (org_id, tenant_id, parent_id, code, name, path, depth, sort_no, status)
VALUES ('${orgId(tenantId, node.code)}', '${sqlText(tenantId)}', '${parentOrgId}', '${sqlText(node.code)}',
        '${sqlText(node.name)}', '${sqlText(node.path)}', ${node.depth}, ${node.sortNo}, 'ACTIVE')
ON DUPLICATE KEY UPDATE parent_id = VALUES(parent_id), name = VALUES(name), path = VALUES(path),
                        depth = VALUES(depth), sort_no = VALUES(sort_no), status = 'ACTIVE';`,
        );
    }
    lines.push('COMMIT;', '');
    return lines.join('\n');
}

function sqlText(value) {
    return String(value).replace(/\\/g, '\\\\').replace(/'/g, "''");
}
