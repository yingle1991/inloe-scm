#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""执行引擎：工具授权 → 参数校验 → 配额 → 模板执行（只读）→ 脱敏 → 审计 → 统一应答。"""
import calendar
import datetime
import time
import uuid

import pymysql

from . import audit as audit_mod
from . import masking
from .config import db_config, load_policy
from .tools import (TOOLS, ParamError, build_deal_query, build_quote_query,
                    build_supplier_search, redact_audit_params, validate)

BUILDERS = {
    "supplier_search": build_supplier_search,
    "deal_query": build_deal_query,
    "quote_query": build_quote_query,
}

BASE_SELECT = (
    "SELECT company_code, MAX(company_name) AS company_name, MAX(company_type_name) AS company_type_name, "
    "MAX(city_name) AS city_name, MAX(district_name) AS district_name, "
    "MAX(belong_supplier_desc) AS belong_supplier_desc, MAX(register_type_desc) AS register_type_desc, "
    "MAX(endisable_status_name) AS endisable_status_name, MAX(member_real_name) AS member_real_name, "
    "MAX(reg_address) AS reg_address, MIN(create_time) AS create_time "
    "FROM dwd_zc_company_base_info WHERE %s = %%s GROUP BY company_code LIMIT 1")

DATA_SCOPE_TOOLS = {"supplier_search", "supplier_profile", "deal_query", "quote_query",
                    "procurement_summary"}


class ScopeError(Exception):
    """组织数据范围绑定冲突或缺失时拒绝查询（失败关闭）。"""


def _scope_text(value):
    return str(value or "").strip()


def _same_scope_value(a, b):
    return _scope_text(a).casefold() == _scope_text(b).casefold()


class Gateway:
    def __init__(self, policy=None, db_cfg=None):
        self.policy = policy or load_policy()
        self.db_cfg = db_cfg or db_config()
        self._asof = None
        self._asof_ts = 0.0

    # ---------------- 基础设施 ----------------
    def _connect(self):
        c = self.db_cfg
        return pymysql.connect(
            host=c["host"], port=c["port"], user=c["user"], password=c["password"],
            database=c["database"] or None, connect_timeout=c["connect_timeout"],
            read_timeout=c["read_timeout"], charset="utf8mb4")

    def _fetch(self, sql, args, limit):
        """只读执行：fetch limit+1 判断是否截断。"""
        conn = self._connect()
        try:
            cur = conn.cursor()
            cur.execute(sql, tuple(args))
            columns = [d[0] for d in (cur.description or [])]
            rows = cur.fetchmany(limit + 1)
            has_more = len(rows) > limit
            cur.close()
            return columns, rows[:limit], has_more
        finally:
            conn.close()

    def _row(self, sql, args=None):
        conn = self._connect()
        try:
            cur = conn.cursor()
            cur.execute(sql, args) if args else cur.execute(sql)
            row = cur.fetchone()
            cur.close()
            return row
        finally:
            conn.close()

    def _scalar(self, sql, args=None):
        row = self._row(sql, args)
        return row[0] if row else None

    def data_as_of(self):
        """数据截至日（动态探测，缓存 300 秒）。口径：成交表 MAX(create_time)。"""
        now = time.time()
        if self._asof is None or now - self._asof_ts > 300:
            v = self._scalar("SELECT MAX(create_time) FROM dwd_zc_scheme_deal_info")
            self._asof = str(v) if v else "未知"
            self._asof_ts = now
        return self._asof

    # ---------------- 主入口 ----------------
    def call(self, tool, params, identity):
        trace_id = uuid.uuid4().hex
        t0 = time.time()
        role = identity.get("role", "")
        rc = (self.policy.get("roles") or {}).get(role)
        params = params if isinstance(params, dict) else {}
        # 审计兜底带上身份里的组织绑定/请求头范围，任何拦截（角色/参数/越权）都可追溯
        scope_for_audit = self._identity_scope_snapshot(identity)

        def done(status, result, **kw):
            scope_value = kw.pop("scope", None) or scope_for_audit
            used = audit_mod.today_usage(self.policy)
            audit_mod.write(self.policy, audit_mod.make_entry(
                trace_id, identity, tool, redact_audit_params(tool, params),
                int((time.time() - t0) * 1000), status,
                quota={"daily_queries_used": used["queries"], "daily_rows_used": used["rows"]},
                scope=scope_value, **kw))
            return result

        def blocked(reason, **kw):
            return done("BLOCKED", {"status": "blocked", "reason": reason, "trace_id": trace_id},
                        block_reason=reason, **kw)

        # 闸门：角色 → 工具授权
        if rc is None:
            return blocked("未知角色 '%s'" % role)
        allowed = rc.get("tools", [])
        if "*" not in allowed and tool not in allowed:
            return blocked("工具 '%s' 不在角色 '%s' 的授权范围内" % (tool, role))
        if tool not in TOOLS:
            return blocked("未知工具 '%s'" % tool)

        # 闸门：参数白名单校验
        try:
            vp = validate(tool, params)
        except ParamError as e:
            return blocked("参数校验未通过：%s" % e)

        # 闸门：配额
        used = audit_mod.today_usage(self.policy)
        if used["queries"] >= rc.get("daily_query_quota", 10 ** 9):
            return blocked("今日查询次数配额已用尽（%s 次）" % rc["daily_query_quota"])
        if used["rows"] >= rc.get("daily_row_quota", 10 ** 9):
            return blocked("今日数据行配额已用尽（%s 行）" % rc["daily_row_quota"])

        level = rc.get("mask_level", "full")
        # 未显式传 limit 时用工具 spec 的默认值，再按角色 max_rows_per_query 收敛
        limit_default = ((TOOLS.get(tool) or {}).get("params", {}).get("limit") or {}).get("default", 20)
        limit = min(vp.get("limit", limit_default), rc.get("max_rows_per_query", 1000))
        scope = None
        scope_meta = None
        if tool in DATA_SCOPE_TOOLS:
            try:
                scope = self._resolve_scope(identity)
            except ScopeError as e:
                return blocked(str(e))
            if scope["kind"] == "company" and not scope["company"]:
                return blocked("当前账号未绑定数据范围公司，无法查询招采数据", scope=scope)
            scope_for_audit = scope
        locked_company = scope["company"] if scope and scope["kind"] == "company" else None

        try:
            if tool == "supplier_profile":
                result, tid, sql_text, sql_args, n_rows = self._supplier_profile(
                    vp, level, locked_company)
            elif tool == "procurement_summary":
                requested = (vp.get("company_name") or "").strip()
                if scope["kind"] == "company":
                    if not self._company_requested_allowed(requested, scope, exact=True):
                        return blocked("当前账号仅可查看本公司（%s）的招采看板，无权查看 '%s'"
                                       % (scope["company"], requested), scope=scope)
                    company = scope["company"]
                else:
                    company = requested or None
                # kind=本次视图口径（有公司过滤即 company），locked=账号能否切换公司（平台管理员 false）
                scope_meta = dict(scope)
                scope_meta.update({"kind": "company" if company else "platform",
                                   "company": company, "company_name": company or ""})
                scope_for_audit = dict(scope_meta)
                result, tid, sql_text, sql_args, n_rows = self._procurement_summary(vp, level, company)
            else:
                if tool == "deal_query":
                    requested = (vp.get("company_name") or "").strip()
                    if not self._company_requested_allowed(requested, scope):
                        return blocked("当前账号仅可查看本公司（%s）的招采数据，无权查看 '%s'"
                                       % (scope["company"], requested), scope=scope)
                tid, sql_text, sql_args = BUILDERS[tool](vp, limit, locked_company)
                columns, rows, has_more = self._fetch(sql_text, sql_args, limit)
                rows = masking.apply_mask(columns, rows,
                                          self.policy.get("sensitive_columns", {}), level)
                result = {"columns": columns, "rows": [list(r) for r in rows], "has_more": has_more}
                n_rows = len(result["rows"])
            asof = self.data_as_of()
        except Exception as e:
            return done("ERROR", {"status": "error", "reason": "查询执行失败：%s" % e, "trace_id": trace_id},
                        block_reason="%s" % e)

        if scope_meta is None and scope is not None:
            scope_meta = dict(scope)
        notes = self._notes(tool, level, asof)
        if scope and tool in DATA_SCOPE_TOOLS and scope["kind"] == "company":
            notes.append("数据范围已按当前账号绑定公司（%s）强制过滤" % scope["company"])
            if tool == "supplier_profile":
                notes.append("供应商基础档案为共享主数据，参与/中标统计已按本公司口径强制过滤")
        elif scope_meta and scope_meta.get("kind") == "company" and scope_meta.get("company"):
            notes.append("当前视图已按公司（%s）过滤" % scope_meta["company"])
        result["meta"] = {
            "data_as_of": asof,
            "mask_level": level,
            "trace_id": trace_id,
            "row_count": n_rows,
            "notes": notes,
        }
        if scope_meta is not None:
            result["meta"]["scope"] = scope_meta
        result["status"] = "ok"
        return done("OK", result, template_id=tid, sql_text=sql_text,
                    sql_params=[str(a) for a in (sql_args or [])], row_count=n_rows,
                    mask_level=level, data_as_of=asof)

    # ---------------- 供应商全景（多查询聚合） ----------------
    def _supplier_profile(self, vp, level, locked_company=None):
        asof = self.data_as_of()
        since = (datetime.datetime.strptime(asof[:10], "%Y-%m-%d").date()
                 - datetime.timedelta(days=365)).isoformat()

        if vp.get("company_code"):
            base_sql, base_args = BASE_SELECT % "company_code", [vp["company_code"]]
        else:
            base_sql, base_args = BASE_SELECT % "company_name", [vp["supplier_name"]]
        columns, rows, _ = self._fetch(base_sql, base_args, 1)
        base_row = rows[0] if rows else None
        if base_row:
            masked = masking.apply_mask(columns, rows, self.policy.get("sensitive_columns", {}), level)
            base_info = dict(zip(columns, list(masked[0])))
            name = str(base_info.get("company_name"))
        else:
            base_info = None
            name = vp.get("supplier_name")
            if not name:
                raise ValueError("基础表未找到该企业，且未提供供应商名称")

        cw = " AND company_name = %s" if locked_company else ""
        qargs = (name, since, locked_company) if locked_company else (name, since)
        participate = self._scalar(
            "SELECT COUNT(DISTINCT scheme_code) FROM dwd_zc_scheme_quote_info "
            "WHERE supplier_name = %s AND create_time >= %s" + cw, qargs) or 0
        win = self._row(
            "SELECT COUNT(*) AS win_cnt, ROUND(SUM(t),2) AS win_amount FROM ("
            "SELECT scheme_code, MAX(COALESCE(tax_total,0)) AS t FROM dwd_zc_scheme_deal_info "
            "WHERE supplier_name = %s AND create_time >= %s" + cw +
            " GROUP BY scheme_code) x", qargs)
        win_cnt = int(win[0]) if win and win[0] is not None else 0
        win_amount = masking.mask_value(win[1], "amount", level)

        profile = {
            "supplier_name": name,
            "period": {"since": since, "until": asof[:10]},
            "participate_scheme_cnt": int(participate),
            "win_scheme_cnt": win_cnt,
            "win_amount": win_amount,
            "base": base_info,
            "note": "中标率需报名∩中标交集口径（P1 提供）；win_amount 为按方案去重的定标金额合计",
        }
        return {"profile": profile}, "T_supplier_profile", base_sql, base_args, 1

    # ---------------- 招采看板汇总（多查询聚合） ----------------
    def _mask_amount(self, v, level):
        """金额脱敏：full→float（JSON 数值）；band/hide→区间字符串。聚合别名不在
        sensitive_columns 内，故在此显式脱敏，口径与 _supplier_profile 一致。"""
        if level == "full":
            try:
                return round(float(v), 2)
            except (TypeError, ValueError):
                return 0.0
        return masking.mask_value(v, "amount", level)

    def _agg_list(self, sql, args, limit, level, with_amount=False):
        cols, rows, _ = self._fetch(sql, args, limit)
        out = []
        for r in rows:
            d = dict(zip(cols, r))
            name = d.get("name")
            item = {"name": str(name) if name is not None else "",
                    "cnt": int(d.get("cnt") or 0)}
            if with_amount:
                item["amount"] = self._mask_amount(d.get("amount"), level)
            out.append(item)
        return out

    def _identity_scope_snapshot(self, identity):
        """拦截审计兜底：把令牌绑定与请求头范围原样带出（不授权，只留痕）。"""
        token = {k: _scope_text(identity.get("token_" + k))
                 for k in ("org_id", "tenant_id", "company_name", "company_code")}
        header = {k: _scope_text(identity.get("header_" + k))
                  for k in ("org_id", "tenant_id", "company_name", "company_code")}
        if not any(token.values()) and not any(header.values()):
            return None
        company = token["company_name"] or header["company_name"] or ""
        return {
            "kind": "company" if company else "unknown",
            "company": company or None,
            "locked": bool(company),
            "source": "token" if token["company_name"] else ("header" if header["company_name"] else "unknown"),
            "org_id": token["org_id"] or header["org_id"],
            "tenant_id": token["tenant_id"] or header["tenant_id"],
            "company_code": token["company_code"] or header["company_code"],
            "company_name": company,
            "token_scope": token,
            "header_scope": header,
        }

    def _company_requested_allowed(self, requested, scope, exact=False):
        if not requested or not scope or scope["kind"] != "company":
            return True
        locked = (scope.get("company") or "").strip()
        req = requested.strip()
        if exact:
            return req == locked
        return req == locked or req.casefold() in locked.casefold()

    def _resolve_scope(self, identity):
        """招采数据范围（所有招采数据工具统一强制）：

        优先级：令牌绑定公司（强锁定，即使 platform 角色也锁定）
        > 请求头绑定公司（只收紧不提权；与令牌/策略冲突则拒绝）
        > policy.procurement_scope 现有策略（platform 管理员 / company 本公司）。
        """
        cfg = self.policy.get("procurement_scope") or {}
        token_org = _scope_text(identity.get("token_org_id"))
        token_tenant = _scope_text(identity.get("token_tenant_id"))
        token_company = _scope_text(identity.get("token_company_name"))
        token_code = _scope_text(identity.get("token_company_code"))
        hdr_org = _scope_text(identity.get("header_org_id"))
        hdr_tenant = _scope_text(identity.get("header_tenant_id"))
        hdr_company = _scope_text(identity.get("header_company_name"))
        hdr_code = _scope_text(identity.get("header_company_code"))

        def conflict(label, bound, requested):
            if bound and requested and not _same_scope_value(bound, requested):
                raise ScopeError("请求%s范围 '%s' 与令牌绑定 '%s' 不一致，已拒绝"
                                 % (label, requested, bound))

        if token_company:
            conflict("组织", token_org, hdr_org)
            conflict("租户", token_tenant, hdr_tenant)
            conflict("公司", token_company, hdr_company)
            conflict("公司编码", token_code, hdr_code)
            return {
                "kind": "company",
                "company": token_company,
                "locked": True,
                "source": "token",
                "org_id": token_org or hdr_org,
                "tenant_id": token_tenant or hdr_tenant,
                "company_code": token_code or hdr_code,
                "company_name": token_company,
            }
        if any((token_org, token_tenant, token_code)):
            raise ScopeError("令牌绑定的组织范围缺少公司名称，无法确定数据范围，已拒绝")

        role = identity.get("role", "")
        uid = str(identity.get("username") or identity.get("user_id") or "")
        platform_users = [str(x) for x in (cfg.get("platform_users") or [])]
        if role in (cfg.get("platform_roles") or []) or uid in platform_users:
            policy_scope = {
                "kind": "platform", "company": None, "locked": False, "source": "policy",
                "org_id": "", "tenant_id": "", "company_code": "", "company_name": "",
            }
        else:
            company = _scope_text((cfg.get("company_by_user") or {}).get(uid)
                                  or cfg.get("company_default") or "")
            policy_scope = {
                "kind": "company", "company": company, "locked": True, "source": "policy",
                "org_id": "", "tenant_id": "", "company_code": "", "company_name": company,
            }

        if hdr_company:
            if policy_scope["kind"] == "company":
                locked = policy_scope.get("company") or ""
                if not locked:
                    raise ScopeError("当前账号未配置策略数据范围公司，无法确定数据范围，已拒绝")
                if not _same_scope_value(hdr_company, locked):
                    raise ScopeError("请求公司范围 '%s' 与令牌策略范围 '%s' 不一致，已拒绝"
                                     "（请为组织铸发绑定公司的专用令牌）" % (hdr_company, locked))
                tightened = dict(policy_scope)
                tightened.update({
                    "source": "policy", "org_id": hdr_org, "tenant_id": hdr_tenant,
                    "company_code": hdr_code, "company_name": locked,
                })
                return tightened
            return {
                "kind": "company",
                "company": hdr_company,
                "locked": True,
                "source": "header",
                "org_id": hdr_org,
                "tenant_id": hdr_tenant,
                "company_code": hdr_code,
                "company_name": hdr_company,
            }
        if any((hdr_org, hdr_tenant, hdr_code)):
            raise ScopeError("请求组织范围缺少公司名称，无法确定数据范围，已拒绝")
        return policy_scope

    def _procurement_summary(self, vp, level, company=None):
        months = int(vp.get("months", 12))
        top_n = int(vp.get("top_n", 10))
        asof = self.data_as_of()
        asof_date = datetime.datetime.strptime(asof[:10], "%Y-%m-%d").date()
        y, m = divmod(asof_date.year * 12 + (asof_date.month - 1) - months, 12)
        m += 1
        since = datetime.date(y, m, min(asof_date.day, calendar.monthrange(y, m)[1])).isoformat()

        # 公司口径=采购单位过滤；全平台=无公司过滤。cw 为 SQL 片段，dargs 组装绑定参数。
        cw = " AND company_name = %s" if company else ""

        def dargs(*tail):
            return (since, company, *tail) if company else (since, *tail)

        if company:
            supplier_cnt = int(self._scalar(
                "SELECT COUNT(DISTINCT supplier_name) FROM dwd_zc_scheme_deal_info "
                "WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw, dargs()) or 0)
        else:
            supplier_cnt = int(self._scalar(
                "SELECT COUNT(DISTINCT company_code) FROM dwd_zc_company_base_info") or 0)
        deal = self._row(
            "SELECT COUNT(*) AS cnt, ROUND(SUM(t),2) AS amount FROM ("
            "SELECT scheme_code, MAX(COALESCE(tax_total,0)) AS t FROM dwd_zc_scheme_deal_info "
            "WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw + " GROUP BY scheme_code) x",
            dargs())
        deal_cnt = int(deal[0]) if deal and deal[0] is not None else 0
        deal_amount = self._mask_amount(deal[1] if deal else None, level)
        quote_cnt = int(self._scalar(
            "SELECT COUNT(DISTINCT scheme_code) FROM dwd_zc_scheme_quote_info "
            "WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw, dargs()) or 0)

        methods = self._agg_list(
            "SELECT purchase_method_desc AS name, COUNT(DISTINCT scheme_code) AS cnt "
            "FROM dwd_zc_scheme_deal_info WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw +
            " AND purchase_method_desc IS NOT NULL GROUP BY purchase_method_desc "
            "ORDER BY cnt DESC LIMIT %s", dargs(top_n), top_n, level)
        if company:
            purchase_companies = []
        else:
            purchase_companies = self._agg_list(
                "SELECT company_name AS name, COUNT(*) AS cnt, ROUND(SUM(t),2) AS amount FROM ("
                "SELECT company_name, scheme_code, MAX(COALESCE(tax_total,0)) AS t "
                "FROM dwd_zc_scheme_deal_info WHERE create_time >= %s AND supplier_name IS NOT NULL "
                "AND company_name IS NOT NULL GROUP BY company_name, scheme_code) x "
                "GROUP BY company_name ORDER BY amount DESC LIMIT %s",
                (since, top_n), top_n, level, with_amount=True)
        top_amount = self._agg_list(
            "SELECT supplier_name AS name, COUNT(*) AS cnt, ROUND(SUM(t),2) AS amount FROM ("
            "SELECT supplier_name, scheme_code, MAX(COALESCE(tax_total,0)) AS t "
            "FROM dwd_zc_scheme_deal_info WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw +
            " GROUP BY supplier_name, scheme_code) x "
            "GROUP BY supplier_name ORDER BY amount DESC LIMIT %s",
            dargs(top_n), top_n, level, with_amount=True)
        top_active = self._agg_list(
            "SELECT supplier_name AS name, COUNT(DISTINCT scheme_code) AS cnt "
            "FROM dwd_zc_scheme_quote_info WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw +
            " GROUP BY supplier_name ORDER BY cnt DESC LIMIT %s",
            dargs(top_n), top_n, level)
        categories = self._agg_list(
            "SELECT category_name AS name, COUNT(DISTINCT scheme_code) AS cnt "
            "FROM dwd_zc_scheme_deal_info WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw +
            " AND category_name IS NOT NULL GROUP BY category_name ORDER BY cnt DESC LIMIT %s",
            dargs(top_n), top_n, level)
        trend_limit = min(months + 2, 60)
        monthly = self._agg_list(
            "SELECT DATE_FORMAT(create_time,'%%Y-%%m') AS name, COUNT(*) AS cnt, "
            "ROUND(SUM(t),2) AS amount FROM ("
            "SELECT scheme_code, MAX(create_time) AS create_time, MAX(COALESCE(tax_total,0)) AS t "
            "FROM dwd_zc_scheme_deal_info WHERE create_time >= %s AND supplier_name IS NOT NULL" + cw +
            " GROUP BY scheme_code) x GROUP BY DATE_FORMAT(create_time,'%%Y-%%m') "
            "ORDER BY name ASC LIMIT %s", dargs(trend_limit), trend_limit, level, with_amount=True)
        if company:
            cities = []
            company_types = []
        else:
            cities = self._agg_list(
                "SELECT city_name AS name, COUNT(DISTINCT company_code) AS cnt "
                "FROM dwd_zc_company_base_info WHERE city_name IS NOT NULL "
                "GROUP BY city_name ORDER BY cnt DESC LIMIT %s", (top_n,), top_n, level)
            company_types = self._agg_list(
                "SELECT company_type_name AS name, COUNT(DISTINCT company_code) AS cnt "
                "FROM dwd_zc_company_base_info WHERE company_type_name IS NOT NULL "
                "GROUP BY company_type_name ORDER BY cnt DESC LIMIT %s", (top_n,), top_n, level)

        lists = [methods, purchase_companies, top_amount, top_active,
                 categories, monthly, cities, company_types]
        n_rows = 4 + sum(len(x) for x in lists)
        stats = {"deal_scheme_cnt": deal_cnt, "deal_amount": deal_amount,
                 "quote_scheme_cnt": quote_cnt}
        if company:
            stats["supplier_cnt"] = supplier_cnt
        else:
            stats["suppliers_total"] = supplier_cnt
        summary = {
            "period": {"months": months, "since": since, "until": asof[:10], "top_n": top_n},
            "stats": stats,
            "methods": methods,
            "purchase_companies": purchase_companies,
            "top_suppliers_amount": top_amount,
            "top_suppliers_active": top_active,
            "categories": categories,
            "monthly": monthly,
            "cities": cities,
            "company_types": company_types,
        }
        sql_text = ("procurement_summary: %s 固定模板聚合（months=%d, top_n=%d, since=%s, company=%s）"
                    % ("公司口径" if company else "全平台", months, top_n, since, company or "-"))
        return {"summary": summary}, "T_procurement_summary", sql_text, \
            [since] + ([company] if company else []), n_rows

    def _notes(self, tool, level, asof):
        notes = []
        if asof:
            notes.append("数据截至 %s（运行时动态探测）" % asof)
        if level == "band":
            notes.append("金额已区间化；编码/姓名/地址已按角色脱敏（band）")
        notes.extend(TOOLS[tool].get("notes", []))
        return notes
