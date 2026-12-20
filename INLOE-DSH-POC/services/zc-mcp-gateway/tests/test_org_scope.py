import datetime
import json
import time
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import quote

from zc_gateway import audit as audit_mod
from zc_gateway import auth
from zc_gateway.engine import Gateway, ScopeError
from zc_gateway.http_server import Handler
from zc_gateway.tools import build_deal_query, build_quote_query, build_supplier_search


COMPANY_A = "唐山市盾石信息技术有限公司"
COMPANY_B = "唐山市盾石装备有限公司"


def make_policy(roles=None, procurement_scope=None):
    return {
        "audit": {"enabled": True, "log_dir": "logs", "retention_days": 1},
        "roles": roles or {
            "analyst": {
                "mask_level": "full",
                "tools": ["supplier_search", "supplier_profile", "deal_query",
                          "quote_query", "procurement_summary"],
                "max_rows_per_query": 100,
                "daily_query_quota": 1000,
                "daily_row_quota": 1000,
            },
            "auditor": {
                "mask_level": "full",
                "tools": ["*"],
                "max_rows_per_query": 100,
                "daily_query_quota": 1000,
                "daily_row_quota": 1000,
            },
        },
        "sensitive_columns": {},
        "procurement_scope": procurement_scope or {
            "platform_roles": ["auditor"],
            "platform_users": [],
            "company_default": COMPANY_A,
            "company_by_user": {},
        },
    }


def make_identity(**overrides):
    base = {
        "role": "analyst",
        "user_id": "u_analyst",
        "username": "analyst",
        "user_name": "测试分析员",
        "dept": "数科",
        "platform": "http",
        "session_id": "",
        "client_ip": "127.0.0.1",
        "auth_method": "token",
        "credential_id": "zt-test",
    }
    base.update(overrides)
    return base


class OrgScopeTestBase(unittest.TestCase):
    def setUp(self):
        self.tmp = TemporaryDirectory()
        self._old_log_dir = __import__("os").environ.get("ZC_LOG_DIR")
        __import__("os").environ["ZC_LOG_DIR"] = self.tmp.name
        self.policy = make_policy()

    def tearDown(self):
        import os
        if self._old_log_dir is None:
            os.environ.pop("ZC_LOG_DIR", None)
        else:
            os.environ["ZC_LOG_DIR"] = self._old_log_dir
        self.tmp.cleanup()

    def gateway(self, policy=None):
        gw = Gateway.__new__(Gateway)
        gw.policy = policy or self.policy
        gw.db_cfg = {}
        gw._asof = "2026-12-01 00:00:00"
        gw._asof_ts = time.time()
        return gw

    def audit_entries(self):
        path = Path(self.tmp.name) / ("audit-%s.jsonl" % datetime.date.today().isoformat())
        if not path.exists():
            return []
        return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


class TokenScopeTest(OrgScopeTestBase):
    def test_mint_and_list_token_scope(self):
        original = auth.TOKENS_PATH
        auth.TOKENS_PATH = Path(self.tmp.name) / "tokens.json"
        try:
            with self.assertRaises(ValueError):
                auth.mint("analyst", "bad", org_id="org_a")
            with self.assertRaises(ValueError):
                auth.mint("analyst", "bad", company_code="C001")
            raw, entry = auth.mint(
                "analyst", "org-a-reader", "u1", "张三", "数科",
                org_id="org_a", tenant_id="tenant_a",
                company_name=COMPANY_A, company_code="C001")
            self.assertTrue(raw.startswith("zc_"))
            self.assertEqual(entry["company_name"], COMPANY_A)
            rows = auth.list_tokens()
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["org_id"], "org_a")
            self.assertEqual(rows[0]["tenant_id"], "tenant_a")
            self.assertEqual(rows[0]["company_name"], COMPANY_A)
            self.assertEqual(rows[0]["company_code"], "C001")
            self.assertNotIn("sha256", rows[0])
        finally:
            auth.TOKENS_PATH = original


class ScopeResolutionTest(OrgScopeTestBase):
    def test_token_binding_locks_company_even_for_platform_role(self):
        gw = self.gateway()
        scope = gw._resolve_scope(make_identity(
            role="auditor",
            token_org_id="org_a", token_tenant_id="tenant_a",
            token_company_name=COMPANY_A, token_company_code="C001",
            header_org_id="org_a", header_tenant_id="tenant_a",
            header_company_name=COMPANY_A, header_company_code="C001"))
        self.assertEqual(scope["kind"], "company")
        self.assertEqual(scope["company"], COMPANY_A)
        self.assertTrue(scope["locked"])
        self.assertEqual(scope["source"], "token")
        self.assertEqual(scope["org_id"], "org_a")
        self.assertEqual(scope["tenant_id"], "tenant_a")
        self.assertEqual(scope["company_code"], "C001")

    def test_token_and_header_conflict_is_blocked(self):
        gw = self.gateway()
        with self.assertRaisesRegex(ScopeError, "请求公司范围"):
            gw._resolve_scope(make_identity(
                token_company_name=COMPANY_A, header_company_name=COMPANY_B))
        with self.assertRaisesRegex(ScopeError, "请求组织范围"):
            gw._resolve_scope(make_identity(
                token_org_id="org_a", token_company_name=COMPANY_A,
                header_org_id="org_b", header_company_name=COMPANY_A))
        with self.assertRaisesRegex(ScopeError, "缺少公司名称"):
            gw._resolve_scope(make_identity(token_org_id="org_a"))

    def test_header_scope_cannot_escalate_policy_company(self):
        gw = self.gateway()
        with self.assertRaisesRegex(ScopeError, "不一致"):
            gw._resolve_scope(make_identity(header_company_name=COMPANY_B))
        same = gw._resolve_scope(make_identity(
            header_org_id="org_a", header_company_name=COMPANY_A, header_company_code="C001"))
        self.assertEqual(same["kind"], "company")
        self.assertEqual(same["company"], COMPANY_A)
        self.assertTrue(same["locked"])
        self.assertEqual(same["org_id"], "org_a")
        self.assertEqual(same["company_code"], "C001")

    def test_header_scope_tightens_platform_user(self):
        gw = self.gateway()
        scope = gw._resolve_scope(make_identity(
            role="auditor", header_org_id="org_b", header_company_name=COMPANY_B))
        self.assertEqual(scope["kind"], "company")
        self.assertEqual(scope["company"], COMPANY_B)
        self.assertTrue(scope["locked"])
        self.assertEqual(scope["source"], "header")

        platform = gw._resolve_scope(make_identity(role="auditor"))
        self.assertEqual(platform["kind"], "platform")
        self.assertIsNone(platform["company"])
        self.assertFalse(platform["locked"])

    def test_policy_default_company_without_bindings(self):
        gw = self.gateway()
        scope = gw._resolve_scope(make_identity())
        self.assertEqual(scope["kind"], "company")
        self.assertEqual(scope["company"], COMPANY_A)
        self.assertTrue(scope["locked"])
        self.assertEqual(scope["source"], "policy")

    def test_request_scope_headers_decode_percent_encoding(self):
        handler = Handler.__new__(Handler)
        handler.headers = {
            "X-Inloe-Org-Id": "org%5Fa",
            "X-Inloe-Tenant-Id": "tenant%5Fa",
            "X-Inloe-Company-Name": quote(COMPANY_A),
            "X-Inloe-Company-Code": "C001",
        }
        parsed = handler._request_scope_headers()
        self.assertEqual(parsed["header_org_id"], "org_a")
        self.assertEqual(parsed["header_tenant_id"], "tenant_a")
        self.assertEqual(parsed["header_company_name"], COMPANY_A)
        self.assertEqual(parsed["header_company_code"], "C001")


class ToolSqlScopeTest(unittest.TestCase):
    def test_supplier_search_scope_adds_exists_filter(self):
        _, sql, args = build_supplier_search({"keyword": "盾石"}, 10, COMPANY_A)
        self.assertIn("EXISTS (SELECT 1 FROM dwd_zc_scheme_quote_info q", sql)
        self.assertIn("q.company_name = %s", sql)
        self.assertIn("d.company_name = %s", sql)
        self.assertEqual(args.count(COMPANY_A), 2)
        self.assertEqual(args[-1], 10)

        _, plain_sql, plain_args = build_supplier_search({"keyword": "盾石"}, 10)
        self.assertNotIn("EXISTS", plain_sql)
        self.assertEqual(plain_args, ["盾石", 10])

    def test_deal_query_scope_forces_exact_company(self):
        _, sql, args = build_deal_query({"company_name": "盾石"}, 20, COMPANY_A)
        self.assertIn("INSTR(company_name, %s) > 0", sql)
        self.assertIn("company_name = %s", sql)
        self.assertIn(COMPANY_A, args)
        self.assertEqual(args[-1], 20)
        self.assertEqual(args[0], "盾石")

        _, plain_sql, plain_args = build_deal_query({"company_name": "盾石"}, 20)
        self.assertNotIn("company_name = %s", plain_sql)
        self.assertEqual(plain_args, ["盾石", 20])

    def test_quote_query_scope_forces_exact_company(self):
        _, sql, args = build_quote_query({"supplier_name": "供应商甲"}, 30, COMPANY_A)
        self.assertIn("company_name = %s", sql)
        self.assertIn(COMPANY_A, args)
        self.assertEqual(args[-1], 30)

        _, plain_sql, plain_args = build_quote_query({"supplier_name": "供应商甲"}, 30)
        self.assertNotIn("company_name = %s", plain_sql)
        self.assertEqual(plain_args, ["1", "供应商甲", 30])


class EngineScopeEnforcementTest(OrgScopeTestBase):
    def locked_identity(self, **overrides):
        base = {
            "token_org_id": "org_a",
            "token_tenant_id": "tenant_a",
            "token_company_name": COMPANY_A,
            "token_company_code": "C001",
        }
        base.update(overrides)
        return make_identity(**base)

    def test_quote_query_enforces_company_and_audits_scope(self):
        gw = self.gateway()
        captured = {}

        def fake_fetch(sql, args, limit):
            captured.update(sql=sql, args=args, limit=limit)
            return ["scheme_code"], [("S1",)], False

        gw._fetch = fake_fetch
        res = gw.call("quote_query", {"supplier_name": "供应商甲"},
                      self.locked_identity())
        self.assertEqual(res["status"], "ok")
        self.assertIn("company_name = %s", captured["sql"])
        self.assertIn(COMPANY_A, captured["args"])
        self.assertEqual(res["meta"]["scope"]["source"], "token")
        self.assertEqual(res["meta"]["scope"]["org_id"], "org_a")
        self.assertEqual(res["meta"]["scope"]["company"], COMPANY_A)
        entries = self.audit_entries()
        self.assertEqual(len(entries), 1)
        self.assertEqual(entries[0]["scope"]["company"], COMPANY_A)
        self.assertEqual(entries[0]["scope"]["org_id"], "org_a")
        self.assertEqual(entries[0]["result"]["status"], "OK")

    def test_deal_query_overreach_is_blocked_and_audited(self):
        gw = self.gateway()
        gw._fetch = lambda *a: self.fail("越权查询不应执行 SQL")
        res = gw.call("deal_query", {"company_name": "其他公司"}, self.locked_identity())
        self.assertEqual(res["status"], "blocked")
        self.assertIn("无权查看", res["reason"])
        entries = self.audit_entries()
        self.assertEqual(entries[0]["result"]["status"], "BLOCKED")
        self.assertEqual(entries[0]["scope"]["company"], COMPANY_A)
        self.assertEqual(entries[0]["scope"]["org_id"], "org_a")
        self.assertIn("其他公司", entries[0]["result"]["block_reason"])

    def test_deal_query_substring_of_locked_company_allowed(self):
        gw = self.gateway()
        captured = {}
        gw._fetch = lambda sql, args, limit: (captured.update(sql=sql, args=args) or
                                              (["scheme_code"], [], False))
        res = gw.call("deal_query", {"company_name": "盾石信息"}, self.locked_identity())
        self.assertEqual(res["status"], "ok")
        self.assertIn(COMPANY_A, captured["args"])
        self.assertIn("盾石信息", captured["args"])

    def test_header_policy_mismatch_blocked_before_sql(self):
        gw = self.gateway()
        gw._fetch = lambda *a: self.fail("范围冲突不应执行 SQL")
        res = gw.call("quote_query", {}, make_identity(header_company_name=COMPANY_B))
        self.assertEqual(res["status"], "blocked")
        self.assertIn("不一致", res["reason"])
        entry = self.audit_entries()[0]
        self.assertEqual(entry["result"]["status"], "BLOCKED")
        self.assertEqual(entry["scope"]["header_scope"]["company_name"], COMPANY_B)

    def test_supplier_profile_filters_participation_and_win_by_company(self):
        gw = self.gateway()
        calls = {"scalar": [], "row": []}

        def fake_fetch(sql, args, limit):
            return ["company_code", "company_name"], [("C_SUP", "供应商甲")], False

        def fake_scalar(sql, args=None):
            calls["scalar"].append((sql, args))
            return 2

        def fake_row(sql, args=None):
            calls["row"].append((sql, args))
            return (1, 1234.5)

        gw._fetch = fake_fetch
        gw._scalar = fake_scalar
        gw._row = fake_row
        res = gw.call("supplier_profile", {"supplier_name": "供应商甲"}, self.locked_identity())
        self.assertEqual(res["status"], "ok")
        self.assertIn("company_name = %s", calls["scalar"][0][0])
        self.assertIn(COMPANY_A, calls["scalar"][0][1])
        self.assertIn("company_name = %s", calls["row"][0][0])
        self.assertIn(COMPANY_A, calls["row"][0][1])
        self.assertEqual(res["meta"]["scope"]["company"], COMPANY_A)
        self.assertEqual(res["profile"]["participate_scheme_cnt"], 2)
        self.assertEqual(res["profile"]["win_scheme_cnt"], 1)

    def test_supplier_profile_platform_has_no_company_filter(self):
        gw = self.gateway()
        calls = {"scalar": [], "row": []}
        gw._fetch = lambda sql, args, limit: (["company_code", "company_name"],
                                              [("C_SUP", "供应商甲")], False)
        gw._scalar = lambda sql, args=None: calls["scalar"].append((sql, args)) or 2
        gw._row = lambda sql, args=None: calls["row"].append((sql, args)) or (1, 1234.5)
        res = gw.call("supplier_profile", {"supplier_name": "供应商甲"},
                      make_identity(role="auditor"))
        self.assertEqual(res["status"], "ok")
        self.assertNotIn("company_name = %s", calls["scalar"][0][0])
        self.assertNotIn("company_name = %s", calls["row"][0][0])
        self.assertEqual(res["meta"]["scope"]["kind"], "platform")

    def test_procurement_summary_scope_and_overreach(self):
        gw = self.gateway()
        seen = {}

        def fake_summary(vp, level, company=None):
            seen["company"] = company
            return {"summary": {}}, "T_procurement_summary", "sql", [company], 1

        gw._procurement_summary = fake_summary
        res = gw.call("procurement_summary", {}, self.locked_identity())
        self.assertEqual(res["status"], "ok")
        self.assertEqual(seen["company"], COMPANY_A)
        self.assertEqual(res["meta"]["scope"]["org_id"], "org_a")
        self.assertEqual(res["meta"]["scope"]["company"], COMPANY_A)

        blocked = gw.call("procurement_summary", {"company_name": COMPANY_B},
                          self.locked_identity())
        self.assertEqual(blocked["status"], "blocked")
        self.assertEqual(seen["company"], COMPANY_A)
        entry = self.audit_entries()[-1]
        self.assertEqual(entry["result"]["status"], "BLOCKED")
        self.assertEqual(entry["scope"]["company"], COMPANY_A)

    def test_procurement_summary_platform_can_select_company(self):
        gw = self.gateway()
        seen = {}

        def fake_summary(vp, level, company=None):
            seen["company"] = company
            return {"summary": {}}, "T_procurement_summary", "sql", [company], 1

        gw._procurement_summary = fake_summary
        res = gw.call("procurement_summary", {"company_name": COMPANY_B},
                      make_identity(role="auditor"))
        self.assertEqual(res["status"], "ok")
        self.assertEqual(seen["company"], COMPANY_B)
        self.assertEqual(res["meta"]["scope"]["kind"], "company")
        self.assertFalse(res["meta"]["scope"]["locked"])
        self.assertEqual(res["meta"]["scope"]["company"], COMPANY_B)

        platform = gw.call("procurement_summary", {}, make_identity(role="auditor"))
        self.assertEqual(platform["status"], "ok")
        self.assertIsNone(seen["company"])
        self.assertEqual(platform["meta"]["scope"]["kind"], "platform")
        self.assertFalse(platform["meta"]["scope"]["locked"])


if __name__ == "__main__":
    unittest.main()
