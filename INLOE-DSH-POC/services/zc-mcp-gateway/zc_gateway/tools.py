#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""工具层（P0 四个）：参数白名单校验 + SQL 模板。

安全要点：
  1. 网关不提供任何自由 SQL 入口，SQL 全部由固定模板生成；
  2. 所有用户输入一律走绑定参数，绝不拼接进 SQL 文本；
  3. 模糊匹配用 INSTR(col, %s) > 0 做字面子串匹配（无通配符语义，杜绝 %/_ 注入放大扫描；
     注：Doris 2.0 不支持 LIKE ... ESCAPE 子句，实测 INSTR 更简更稳）；
  4. 未声明的参数直接拒绝（防提示注入夹带字段）。
"""
import datetime
import re

DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


class ParamError(ValueError):
    pass


def _check_str(name, v, spec):
    if not isinstance(v, str):
        raise ParamError("参数 %s 应为字符串" % name)
    v = v.strip()
    if len(v) > spec.get("max_len", 64):
        raise ParamError("参数 %s 超长（上限 %d 字符），已拒绝" % (name, spec["max_len"]))
    if spec.get("enum") and v not in spec["enum"]:
        raise ParamError("参数 %s 取值必须是 %s 之一" % (name, "/".join(spec["enum"])))
    return v


def _check_int(name, v, spec):
    if isinstance(v, bool):
        raise ParamError("参数 %s 应为整数" % name)
    try:
        n = int(v)
    except Exception:
        raise ParamError("参数 %s 应为整数" % name)
    lo, hi = spec.get("min", 1), spec.get("max", 100000)
    if n < lo or n > hi:
        raise ParamError("参数 %s 超出允许范围 %d..%d" % (name, lo, hi))
    return n


def _check_boolean(name, v):
    if isinstance(v, bool):
        return v
    if isinstance(v, (int, float)) and v in (0, 1):
        return bool(v)
    if isinstance(v, str) and v.strip().lower() in ("true", "false", "1", "0"):
        return v.strip().lower() in ("true", "1")
    raise ParamError("参数 %s 应为布尔值" % name)


def _check_number(name, v, spec):
    if isinstance(v, bool):
        raise ParamError("参数 %s 应为数字" % name)
    try:
        n = float(v)
    except Exception:
        raise ParamError("参数 %s 应为数字" % name)
    lo, hi = spec.get("min", 0), spec.get("max", 1)
    if n < lo or n > hi:
        raise ParamError("参数 %s 超出允许范围 %s..%s" % (name, lo, hi))
    return n


def _check_date(name, v, spec):
    if not isinstance(v, str) or not DATE_RE.match(v):
        raise ParamError("参数 %s 应为 YYYY-MM-DD 格式日期" % name)
    try:
        datetime.datetime.strptime(v, "%Y-%m-%d")
    except Exception:
        raise ParamError("参数 %s 不是有效日期" % name)
    return v


TOOLS = {
    "supplier_search": {
        "description": "供应商检索：按名称关键字（模糊）或企业编码（精确）检索供应商档案，"
                       "返回按企业去重的信息并汇总其供货品类。",
        "params": {
            "keyword": {"type": "string", "max_len": 50, "desc": "供应商名称关键字（模糊匹配）"},
            "company_code": {"type": "string", "max_len": 32, "desc": "企业编码（精确匹配）"},
            "city": {"type": "string", "max_len": 64, "desc": "所在城市（精确匹配，如“唐山市”）"},
            "limit": {"type": "integer", "default": 20, "min": 1, "max": 200, "desc": "返回条数"},
        },
        "require_any": ["keyword", "company_code"],
        "notes": ["基础表粒度为「企业 × 供货品类」，返回已按 company_code 去重聚合并汇总供货品类"],
    },
    "supplier_profile": {
        "description": "供应商全景：基础档案 + 近一年参与/中标方案数（去重口径）与中标金额。"
                       "名称需精确匹配，建议先用 supplier_search 确认。",
        "params": {
            "supplier_name": {"type": "string", "max_len": 200, "desc": "供应商全称（精确匹配）"},
            "company_code": {"type": "string", "max_len": 32, "desc": "企业编码（精确匹配）"},
        },
        "require_any": ["supplier_name", "company_code"],
        "notes": ["统计区间默认近一年（相对数据截至日动态计算）",
                  "中标金额为按方案去重（MAX(tax_total)）后的定标合计",
                  "中标率需报名∩中标交集口径，P1 版本提供"],
    },
    "deal_query": {
        "description": "中标/定标记录检索：按供应商（精确）、项目名称（模糊）、采购单位（模糊）、"
                       "采购方式、时间范围查询，按方案（标段）去重返回。",
        "params": {
            "supplier_name": {"type": "string", "max_len": 200, "desc": "中标供应商全称（精确匹配）"},
            "project_name": {"type": "string", "max_len": 60, "desc": "项目名称关键字（模糊匹配）"},
            "company_name": {"type": "string", "max_len": 100, "desc": "采购单位名称关键字（模糊匹配）"},
            "purchase_method_desc": {"type": "string", "max_len": 32, "desc": "采购方式（精确，如“单一来源”“询比价”）"},
            "date_from": {"type": "date", "desc": "方案创建时间起（含），YYYY-MM-DD"},
            "date_to": {"type": "date", "desc": "方案创建时间止（含），YYYY-MM-DD"},
            "limit": {"type": "integer", "default": 20, "min": 1, "max": 200, "desc": "返回条数"},
        },
        "notes": ["tax_total 为方案级整单含税金额（同方案按 scheme_code 去重后取值）",
                  "“已定标”= supplier_name 非空；create_time 为方案创建时间（非定标时间）"],
    },
    "quote_query": {
        "description": "报价记录检索：按供应商（精确）、项目名称（模糊）、物料三级品类、时间范围查询报价明细。"
                       "默认仅返回实际报价（is_quote='1'）。",
        "params": {
            "supplier_name": {"type": "string", "max_len": 200, "desc": "报价供应商全称（精确匹配）"},
            "project_name": {"type": "string", "max_len": 60, "desc": "项目名称关键字（模糊匹配）"},
            "big_class_name": {"type": "string", "max_len": 64, "desc": "物料大类（精确）"},
            "mid_class_name": {"type": "string", "max_len": 64, "desc": "物料中类（精确）"},
            "small_class_name": {"type": "string", "max_len": 64, "desc": "物料小类（精确）"},
            "is_quote": {"type": "string", "enum": ["1", "0", "all"], "default": "1",
                         "desc": "是否仅实际报价：1=是（默认）/ 0=否 / all=全部"},
            "date_from": {"type": "date", "desc": "记录时间起（含），YYYY-MM-DD"},
            "date_to": {"type": "date", "desc": "记录时间止（含），YYYY-MM-DD"},
            "limit": {"type": "integer", "default": 20, "min": 1, "max": 200, "desc": "返回条数"},
        },
        "notes": ["tax_total 为该供应商该方案的报价总额（含税）",
                  "明细行金额另有 detail_* 列，本工具默认返回 tax_total"],
    },
    "procurement_summary": {
        "description": "招采看板汇总（按权限分流）：管理员（platform）默认全平台概览，可用 company_name 切换看某公司；"
                       "非管理员（company）强制锁定本公司（采购单位口径），越权公司被拒绝。"
                       "返回成交方案数与去重成交金额、参与报价方案数、供应商数，以及采购方式 / 中标金额 TOP 供应商 / "
                       "参与最活跃供应商 / 成交品类 / 月度成交趋势；全平台另含采购单位 TOP / 供应商城市 / 类型分布。"
                       "服务端固定模板聚合，金额按角色脱敏，范围在服务端强制。",
        "params": {
            "months": {"type": "integer", "default": 12, "min": 1, "max": 60,
                       "desc": "统计近 N 月（相对数据截至日动态计算，默认 12）"},
            "top_n": {"type": "integer", "default": 10, "min": 3, "max": 20,
                      "desc": "各榜单返回条数（默认 10）"},
            "company_name": {"type": "string", "max_len": 100,
                             "desc": "采购单位口径公司全称。管理员可省略=全平台、或指定公司；非管理员省略=本公司、指定他司=拒绝"},
        },
        "notes": ["成交金额按方案 scheme_code 去重 MAX(tax_total) 后合计；供应商总数按 company_code 去重",
                  "统计区间相对数据截至日动态计算；create_time 为方案创建时间（非定标时间）",
                  "城市 / 类型 / 采购单位 TOP 为全平台口径（不受 months 限制）；公司口径不返回这三项",
                  "数据范围由 procurement_scope 策略在服务端强制：platform=全平台，company=仅本公司"],
    },
}


def validate(tool, params):
    """白名单校验：未声明参数拒绝、类型/长度/枚举/范围全查。返回清洗后的参数。"""
    spec = TOOLS[tool]
    if not isinstance(params, dict):
        raise ParamError("参数应为 JSON 对象")
    out = {}
    for k, v in params.items():
        if k not in spec["params"]:
            raise ParamError("未知参数 %s（已拒绝）" % k)
        if v is None or (isinstance(v, str) and not v.strip()):
            continue
        s = spec["params"][k]
        t = s["type"]
        if t == "string":
            out[k] = _check_str(k, v, s)
        elif t == "integer":
            out[k] = _check_int(k, v, s)
        elif t == "number":
            out[k] = _check_number(k, v, s)
        elif t == "date":
            out[k] = _check_date(k, v, s)
        elif t == "boolean":
            out[k] = _check_boolean(k, v)
    for r in spec.get("required", []):
        if r not in out:
            raise ParamError("缺少必填参数 %s" % r)
    ra = spec.get("require_any") or []
    if ra and not any(x in out for x in ra):
        raise ParamError("至少提供以下参数之一：%s" % "、".join(ra))
    return out


def json_schema(tool):
    spec = TOOLS[tool]
    props = {}
    for name, s in spec["params"].items():
        p = {"description": s.get("desc", "")}
        if s["type"] == "string":
            p["type"] = "string"
            p["maxLength"] = s.get("max_len", 64)
            if s.get("enum"):
                p["enum"] = s["enum"]
            if s.get("default"):
                p["default"] = s["default"]
        elif s["type"] == "integer":
            p["type"] = "integer"
            p["minimum"] = s.get("min", 1)
            p["maximum"] = s.get("max", 100000)
            if s.get("default") is not None:
                p["default"] = s["default"]
        elif s["type"] == "number":
            p["type"] = "number"
            p["minimum"] = s.get("min", 0)
            p["maximum"] = s.get("max", 1)
            if s.get("default") is not None:
                p["default"] = s["default"]
        elif s["type"] == "date":
            p["type"] = "string"
            p["pattern"] = DATE_RE.pattern
        elif s["type"] == "boolean":
            p["type"] = "boolean"
            if s.get("default") is not None:
                p["default"] = s["default"]
        props[name] = p
    schema = {"type": "object", "properties": props, "additionalProperties": False}
    if spec.get("required"):
        schema["required"] = spec["required"]
    return schema


# ---------------- SQL 模板（固定文本 + 绑定参数） ----------------

def build_supplier_search(p, limit, scope_company=None):
    where, args = [], []
    if p.get("keyword"):
        where.append("INSTR(b.company_name, %s) > 0")
        args.append(p["keyword"])
    if p.get("company_code"):
        where.append("b.company_code = %s")
        args.append(p["company_code"])
    if p.get("city"):
        where.append("b.city_name = %s")
        args.append(p["city"])
    if scope_company is not None:
        where.append(
            "(EXISTS (SELECT 1 FROM dwd_zc_scheme_quote_info q "
            "WHERE q.supplier_name = b.company_name AND q.company_name = %s) "
            "OR EXISTS (SELECT 1 FROM dwd_zc_scheme_deal_info d "
            "WHERE d.supplier_name = b.company_name AND d.company_name = %s))")
        args.extend([scope_company, scope_company])
    sql = (
        "SELECT b.company_code, MAX(b.company_name) AS company_name, "
        "MAX(b.company_type_name) AS company_type_name, "
        "MAX(b.city_name) AS city_name, MAX(b.district_name) AS district_name, "
        "MAX(b.belong_supplier_desc) AS belong_supplier_desc, "
        "MAX(b.register_type_desc) AS register_type_desc, "
        "MAX(b.endisable_status_name) AS endisable_status_name, "
        "MAX(b.member_real_name) AS member_real_name, "
        "MAX(b.reg_address) AS reg_address, MIN(b.create_time) AS create_time, "
        "GROUP_CONCAT(DISTINCT b.material_cate_name) AS material_cate_names "
        "FROM dwd_zc_company_base_info b WHERE " + " AND ".join(where) +
        " GROUP BY b.company_code ORDER BY 2 LIMIT %s")
    args.append(limit)
    return "T_supplier_search", sql, args


def build_deal_query(p, limit, scope_company=None):
    where = ["supplier_name IS NOT NULL"]
    args = []
    if p.get("supplier_name"):
        where.append("supplier_name = %s")
        args.append(p["supplier_name"])
    if p.get("project_name"):
        where.append("INSTR(project_name, %s) > 0")
        args.append(p["project_name"])
    if p.get("company_name"):
        where.append("INSTR(company_name, %s) > 0")
        args.append(p["company_name"])
    if scope_company is not None:
        where.append("company_name = %s")
        args.append(scope_company)
    if p.get("purchase_method_desc"):
        where.append("purchase_method_desc = %s")
        args.append(p["purchase_method_desc"])
    if p.get("date_from"):
        where.append("create_time >= %s")
        args.append(p["date_from"])
    if p.get("date_to"):
        to_excl = (datetime.datetime.strptime(p["date_to"], "%Y-%m-%d").date()
                   + datetime.timedelta(days=1)).isoformat()
        where.append("create_time < %s")
        args.append(to_excl)
    sql = (
        "SELECT scheme_code, MAX(scheme_name) AS scheme_name, MAX(project_name) AS project_name, "
        "MAX(purchase_method_desc) AS purchase_method_desc, MAX(company_name) AS company_name, "
        "MAX(purchase_company_name) AS purchase_company_name, MAX(bu_name) AS bu_name, "
        "MAX(bid_area_name) AS bid_area_name, MAX(supplier_name) AS supplier_name, "
        "ROUND(MAX(COALESCE(tax_total,0)),2) AS tax_total, MIN(create_time) AS create_time "
        "FROM dwd_zc_scheme_deal_info WHERE " + " AND ".join(where) +
        " GROUP BY scheme_code ORDER BY 11 DESC LIMIT %s")
    # 注：ORDER BY 用列序号（11=create_time）规避别名遮蔽——Doris 会把 ORDER BY MIN(create_time)
    # 按别名解析成 MIN(MIN(...)) 而报嵌套聚合错误。
    args.append(limit)
    return "T_deal_query", sql, args


def build_quote_query(p, limit, scope_company=None):
    where = ["supplier_name IS NOT NULL"]
    args = []
    is_quote = p.get("is_quote", "1")
    if is_quote in ("1", "0"):
        where.append("is_quote = %s")
        args.append(is_quote)
    if p.get("supplier_name"):
        where.append("supplier_name = %s")
        args.append(p["supplier_name"])
    if p.get("project_name"):
        where.append("INSTR(project_name, %s) > 0")
        args.append(p["project_name"])
    if scope_company is not None:
        where.append("company_name = %s")
        args.append(scope_company)
    if p.get("big_class_name"):
        where.append("big_class_name = %s")
        args.append(p["big_class_name"])
    if p.get("mid_class_name"):
        where.append("mid_class_name = %s")
        args.append(p["mid_class_name"])
    if p.get("small_class_name"):
        where.append("small_class_name = %s")
        args.append(p["small_class_name"])
    if p.get("date_from"):
        where.append("create_time >= %s")
        args.append(p["date_from"])
    if p.get("date_to"):
        to_excl = (datetime.datetime.strptime(p["date_to"], "%Y-%m-%d").date()
                   + datetime.timedelta(days=1)).isoformat()
        where.append("create_time < %s")
        args.append(to_excl)
    sql = (
        "SELECT scheme_code, scheme_name, project_name, company_name, bu_name, supplier_name, "
        "supplier_level, qual_status_desc, big_class_name, mid_class_name, small_class_name, "
        "quantity, unit, tax_total, create_time "
        "FROM dwd_zc_scheme_quote_info WHERE " + " AND ".join(where) +
        " ORDER BY create_time DESC LIMIT %s")
    args.append(limit)
    return "T_quote_query", sql, args

def redact_audit_params(tool, params):
    """审计前参数摘要化：spec 里声明 audit_param_redact 的字段只记长度，不落原文。"""
    redact = (TOOLS.get(tool) or {}).get("audit_param_redact") or []
    if not redact or not isinstance(params, dict):
        return params
    out = dict(params)
    for key in redact:
        if key in out:
            out[key] = "[redacted:%d_chars]" % len(str(out[key]))
    return out

