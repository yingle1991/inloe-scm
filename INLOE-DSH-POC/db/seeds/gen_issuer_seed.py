#!/usr/bin/env python3
"""由 issuer-rule-annotation.csv 生成规则种子 SQL（幂等）。用法: gen_issuer_seed.py <csv> <out.sql>"""
import csv, json, sys
src, out = sys.argv[1], sys.argv[2]
rows = list(csv.DictReader(open(src, encoding='utf-8-sig')))
TENANT = 'tenant_001'  # 与登录租户一致（CHAR(26) 自动补空格，勿零填充）
LEVEL = {'致命':'fatal','严重':'serious','一般':'general','建议':'advice'}
KIND = {'法规红线':'legal','经验预警':'experience','无':'legal'}
def esc(s): return "'" + str(s or '').replace('\\','\\\\').replace("'","\\'") + "'"
lines = [f"-- 招标侧规则种子：{len(rows)}条标注导入（幂等，可重跑）", "SET NAMES utf8mb4;"]
for r in rows:
    rid = r['编号']
    lines.append(
      "INSERT INTO issuer_rule (rule_id,tenant_id,name,part,dimension,risk_level,judge_type,enabled,created_by) VALUES "
      f"({esc(rid)},{esc(TENANT)},{esc(r['规则名(简)'])},{esc(r['部分'])},{esc(r['维度'])},{esc(LEVEL.get(r['原风险等级'],'general'))},{esc(r['分型(A/B/C)'])},1,'seed') "
      "ON DUPLICATE KEY UPDATE name=VALUES(name),part=VALUES(part),dimension=VALUES(dimension),risk_level=VALUES(risk_level),judge_type=VALUES(judge_type);")
    params = json.dumps({'desc':r['判定点简述'],'threshold':r['阈值参数'],'fields':r['所需字段/数据'],'note':r['备注(去重映射等)']}, ensure_ascii=False)
    lines.append(
      "INSERT INTO issuer_rule_checkpoint (checkpoint_id,tenant_id,rule_id,executor_type,threshold_kind,params_json,enabled,sort_no) VALUES "
      f"({esc(rid+'#1')},{esc(TENANT)},{esc(rid)},{esc(r['执行器类型'])},{esc(KIND.get(r['阈值类型(法规红线/经验预警/无)'],'legal'))},{esc(params)},1,1) "
      "ON DUPLICATE KEY UPDATE executor_type=VALUES(executor_type),threshold_kind=VALUES(threshold_kind),params_json=VALUES(params_json);")
open(out,'w',encoding='utf-8').write('\n'.join(lines)+'\n')
print('rules',len(rows))
