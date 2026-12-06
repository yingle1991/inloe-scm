#!/usr/bin/env python3
"""把《采购文件审核负面清单（企业版）》xlsx 映射为标注清单导入 CSV。

用途：集团默认清单的每次修订，用同一脚本重新生成 CSV 再导入 /api/annotations/import。
用法：python3 scripts/negative-checklist-to-csv.py <xlsx> [out.csv]
输出列：group,clause,content,consequence,keywords（UTF-8 BOM，可被导入接口与 Excel 直接读取）。
"""
import csv
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

NS = {'m': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
LEVEL_LABEL = {'🔴': '🔴致命', '🟠': '🟠严重', '🟡': '🟡一般', '🟢': '🟢建议'}


def col_index(ref):
    m = re.match(r'([A-Z]+)', ref)
    n = 0
    for ch in m.group(1):
        n = n * 26 + ord(ch) - 64
    return n


def load_sheets(path):
    with zipfile.ZipFile(path) as z:
        shared = []
        if 'xl/sharedStrings.xml' in z.namelist():
            root = ET.fromstring(z.read('xl/sharedStrings.xml'))
            shared = [
                ''.join(t.text or '' for t in si.iter('{%s}t' % NS['m']))
                for si in root.findall('m:si', NS)
            ]
        wb = ET.fromstring(z.read('xl/workbook.xml'))
        rels = ET.fromstring(z.read('xl/_rels/workbook.xml.rels'))
        relmap = {r.get('Id'): r.get('Target') for r in rels}
        sheets = {}
        for s in wb.find('m:sheets', NS):
            target = relmap[s.get('{%s}id' % 'http://schemas.openxmlformats.org/officeDocument/2006/relationships')]
            target = target.lstrip('/')
            if not target.startswith('xl/'):
                target = 'xl/' + target
            root = ET.fromstring(z.read(target))
            rows = []
            for row in root.iter('{%s}row' % NS['m']):
                cells = {}
                for c in row.findall('m:c', NS):
                    t = c.get('t')
                    v = c.find('m:v', NS)
                    if t == 's' and v is not None:
                        val = shared[int(v.text)]
                    elif t == 'inlineStr':
                        val = ''.join(x.text or '' for x in c.iter('{%s}t' % NS['m']))
                    else:
                        val = v.text if v is not None else ''
                    if val != '':
                        cells[col_index(c.get('r'))] = val.strip()
                if cells:
                    rows.append(cells)
            sheets[s.get('name')] = rows
        return sheets


def header_row(rows, marker):
    for i, row in enumerate(rows):
        if marker in row.values():
            return i, row
    raise SystemExit(f'找不到表头：{marker}')


def columns(header):
    return {name: col for col, name in header.items()}


def text(row, cols, name):
    return row.get(cols.get(name), '')


def clip(s, limit):
    return s if len(s) <= limit else s[:limit - 1] + '…'


def level_of(raw, fallback_text=''):
    for emoji, label in LEVEL_LABEL.items():
        if emoji in (raw or '') or emoji in (fallback_text or ''):
            return label
    return ''


def build(path):
    sheets = load_sheets(path)
    items = []

    rows = sheets['合规性审核']
    start, header = header_row(rows, '编号')
    cols = columns(header)
    for row in rows[start + 1:]:
        no = text(row, cols, '编号')
        if not no:
            continue
        group = '合规-' + text(row, cols, '审核维度')
        content = '；'.join(filter(None, [
            text(row, cols, '负面事项描述'),
            '判定：' + text(row, cols, '判定标准（红线/阈值）') if text(row, cols, '判定标准（红线/阈值）') else '',
            '依据：' + text(row, cols, '法规依据') if text(row, cols, '法规依据') else '',
            '整改：' + text(row, cols, '整改方向') if text(row, cols, '整改方向') else '',
        ]))
        keywords = re.sub(r"['‘’\"“”]", '', text(row, cols, '典型违规表述示例'))
        items.append([group, no, content, level_of(text(row, cols, '风险等级')), clip(keywords, 512)])

    rows = sheets['完整性审核']
    start, header = header_row(rows, '必含要素')
    cols = columns(header)
    method_names = ['招标', '竞价', '询比价', '竞争性谈判(磋商)', '单一来源', '直接采购']
    for i, row in enumerate(rows[start + 1:], 1):
        element = text(row, cols, '必含要素')
        if not element:
            continue
        applicable = [m for m in method_names if text(row, cols, m) in ('✓', '视项目')]
        missing = text(row, cols, '缺失后果')
        content = '；'.join(filter(None, [
            '必含要素：' + element,
            '适用方式：' + '、'.join(applicable) if applicable else '',
            '缺失后果：' + missing if missing else '',
            '补充建议：' + text(row, cols, '补充建议') if text(row, cols, '补充建议') else '',
        ]))
        items.append(['完整性审核', f'完整性-{i:02d}', content,
                      level_of('', missing), clip('、'.join(applicable), 512)])

    rows = sheets['逻辑一致性']
    start, header = header_row(rows, '校验维度')
    cols = columns(header)
    for i, row in enumerate(rows[start + 1:], 1):
        check = text(row, cols, '校验类型')
        if not check:
            continue
        group = '逻辑-' + text(row, cols, '校验维度')
        content = '；'.join(filter(None, [
            '校验类型：' + check,
            '校验规则：' + text(row, cols, '校验规则'),
            '常见矛盾：' + text(row, cols, '常见矛盾表现') if text(row, cols, '常见矛盾表现') else '',
            '修正原则：' + text(row, cols, '修正原则') if text(row, cols, '修正原则') else '',
        ]))
        items.append([group, f'逻辑-{i:02d}', content, level_of(text(row, cols, '风险等级')), clip(check, 512)])

    rows = sheets['风险性审核']
    start, header = header_row(rows, '编号')
    cols = columns(header)
    for row in rows[start + 1:]:
        no = text(row, cols, '编号')
        if not no:
            continue
        group = '风险-' + text(row, cols, '风险类型')
        content = '；'.join(filter(None, [
            '风险表现：' + text(row, cols, '风险表现'),
            '判定标准：' + text(row, cols, '判定标准') if text(row, cols, '判定标准') else '',
            '后果预测：' + text(row, cols, '后果预测') if text(row, cols, '后果预测') else '',
            '规避建议：' + text(row, cols, '规避建议') if text(row, cols, '规避建议') else '',
        ]))
        items.append([group, no, content, level_of(text(row, cols, '风险等级')),
                      clip(text(row, cols, '判定标准'), 512)])

    for group, clause, content, consequence, keywords in items:
        assert len(group) <= 64, group
        assert len(clause) <= 64, clause
        assert len(content) <= 2000, (clause, len(content))
        assert len(consequence) <= 128, consequence
        assert len(keywords) <= 512, clause
    assert len(items) <= 300, len(items)
    return items


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    items = build(sys.argv[1])
    out = sys.argv[2] if len(sys.argv) > 2 else None
    stream = open(out, 'w', encoding='utf-8-sig', newline='') if out else sys.stdout
    writer = csv.writer(stream)
    writer.writerow(['group', 'clause', 'content', 'consequence', 'keywords'])
    writer.writerows(items)
    if out:
        stream.close()
    counts = {}
    for group, *_ in items:
        counts[group] = counts.get(group, 0) + 1
    print(f'items={len(items)} groups={len(counts)}', file=sys.stderr)
    for group, count in counts.items():
        print(f'  {group}\t{count}', file=sys.stderr)


if __name__ == '__main__':
    main()
