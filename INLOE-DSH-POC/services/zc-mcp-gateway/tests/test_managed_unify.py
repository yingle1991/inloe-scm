import json
import os
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import mock

from zc_gateway import managed as managed_mod


class FakeResponse:
    def __init__(self, body):
        self._body = json.dumps(body).encode("utf-8")

    def read(self):
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


class ManagedUnifyTest(unittest.TestCase):
    def setUp(self):
        self.tmp = TemporaryDirectory()
        self._old_path = managed_mod.MANAGED_PATH
        managed_mod.MANAGED_PATH = Path(self.tmp.name) / "managed_settings.json"
        managed_mod._backend_cache.update({"at": 0.0, "base_url": "", "value": None})

    def tearDown(self):
        managed_mod.MANAGED_PATH = self._old_path
        managed_mod._backend_cache.update({"at": 0.0, "base_url": "", "value": None})
        self.tmp.cleanup()

    def _seed(self):
        data = {
            "apps": {
                "inloe": {
                    "updated_at": "2026-11-16T18:36:30",
                    "model": {
                        "managed": True,
                        "label": "static",
                        "settings": [],
                        "credentials": [],
                        "hidden_sections": [],
                    },
                    "branding": {
                        "managed": True,
                        "label": "品牌",
                        "settings": [{"ns": "branding", "patch": {"title": "Inloe"}}],
                        "credentials": [],
                        "hidden_sections": [],
                    },
                }
            }
        }
        managed_mod._save(data)

    def test_admin_view_hides_model_section_but_keeps_other_sections(self):
        self._seed()
        view = managed_mod.admin_view("inloe")
        self.assertNotIn("model", view)
        self.assertIn("branding", view)
        masked_apps = managed_mod.get_managed_masked("inloe")
        self.assertIn("model", masked_apps)

    def test_set_managed_rejects_model_section_for_inloe(self):
        self._seed()
        with self.assertRaises(ValueError):
            managed_mod.set_managed("inloe", {
                "model": {"managed": True, "settings": [], "credentials": []},
            })

    def test_set_managed_preserves_static_model_section_when_saving_other_sections(self):
        self._seed()
        saved = managed_mod.set_managed("inloe", {
            "branding": {
                "managed": True,
                "label": "品牌",
                "settings": [{"ns": "branding", "patch": {"title": "新标题"}}],
            }
        })
        self.assertIn("branding", saved)
        stored = managed_mod.get_managed("inloe")
        self.assertIn("model", stored)
        self.assertEqual(stored["model"]["label"], "static")
        self.assertEqual(stored["branding"]["settings"][0]["patch"]["title"], "新标题")

    def test_get_managed_for_app_merges_derived_model_section(self):
        self._seed()
        derived = {
            "managed": True,
            "label": "derived",
            "settings": [{"ns": "llm-pi-ai", "patch": {"providers": {}}}],
            "credentials": [{"ref": "INLOE_PROVIDER_KEY_DEMO", "value": "sk-demo"}],
            "hidden_sections": [],
        }
        with mock.patch.object(managed_mod, "fetch_platform_model_section", return_value=derived):
            data = managed_mod.get_managed_for_app("inloe")
        self.assertEqual(data["model"]["label"], "derived")
        self.assertEqual(data["model"]["credentials"][0]["ref"], "INLOE_PROVIDER_KEY_DEMO")
        self.assertIn("branding", data)

    def test_get_managed_for_app_falls_back_to_static_when_backend_unavailable(self):
        self._seed()
        with mock.patch.object(managed_mod, "fetch_platform_model_section", return_value=None):
            data = managed_mod.get_managed_for_app("inloe")
        self.assertEqual(data["model"]["label"], "static")

    def test_fetch_platform_model_section_parses_backend_response(self):
        body = {
            "app": "inloe",
            "sections": {
                "model": {
                    "managed": True,
                    "label": "INLOE 管理端「模型配置」自动下发",
                    "settings": [{"ns": "llm-deepseek", "patch": {"apiKeyEnv": "DEEPSEEK_API_KEY"}}],
                    "credentials": [{"ref": "DEEPSEEK_API_KEY", "value": "sk-test"}],
                    "hidden_sections": [],
                }
            },
        }
        env = {
            "INLOE_API_BASE_URL": "http://api:8080",
            "INLOE_INTERNAL_TOKEN_SECRET": "internal-secret",
            "INLOE_TENANT": "tenant_001",
        }
        with mock.patch.dict(os.environ, env, clear=False), \
                mock.patch.object(managed_mod.urllib.request, "urlopen", return_value=FakeResponse(body)) as urlopen:
            section = managed_mod.fetch_platform_model_section()
        self.assertIsNotNone(section)
        self.assertEqual(section["label"], "INLOE 管理端「模型配置」自动下发")
        self.assertEqual(section["settings"][0]["ns"], "llm-deepseek")
        request = urlopen.call_args[0][0]
        self.assertIn("/internal/model-providers/managed?", request.full_url)
        self.assertIn("app=inloe", request.full_url)
        self.assertIn("tenant=tenant_001", request.full_url)
        self.assertEqual(request.get_header("X-internal-token"), "internal-secret")

    def test_fetch_platform_model_section_requires_base_url_and_secret(self):
        with mock.patch.dict(os.environ, {"INLOE_API_BASE_URL": "", "INLOE_INTERNAL_TOKEN_SECRET": ""}, clear=False):
            self.assertIsNone(managed_mod.fetch_platform_model_section())


if __name__ == "__main__":
    unittest.main()
