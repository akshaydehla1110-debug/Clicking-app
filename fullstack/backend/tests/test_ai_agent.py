import tempfile
import unittest
from pathlib import Path
import importlib.util
import sys

APP_DIR = Path(__file__).resolve().parent.parent / "app"


def _load_module(name: str, filename: str):
    spec = importlib.util.spec_from_file_location(name, APP_DIR / filename)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


agent_memory = _load_module("app_agent_memory", "agent_memory.py")
agent_planner = _load_module("app_agent_planner", "agent_planner.py")


class AgentMemoryStoreTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.db_path = str(Path(self._tmp.name) / "test_ai.db")
        self.store = agent_memory.AgentMemoryStore(self.db_path)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_task_tool_execution_memory_and_preferences_roundtrip(self) -> None:
        task = self.store.create_task(
            command="Check all saved proxies",
            normalized_intent="check_all_proxies",
            planner_mode="gemini",
            plan_steps=[{"step_index": 1, "tool_name": "check_all_proxies", "status": "PENDING"}],
        )
        tid = task["id"]
        self.assertEqual(task["status"], "PENDING")
        self.assertEqual(task["total_steps"], 1)

        self.store.record_tool_execution(
            task_id=tid,
            step_index=1,
            tool_name="check_all_proxies",
            args={},
            status="COMPLETED",
            duration_ms=145,
            result={"working": 3, "failed": 1},
        )
        updated = self.store.update_task(
            tid,
            status="COMPLETED",
            progress_pct=100,
            summary="Checked 4 proxies: 3 working, 1 failed.",
            report={"working": 3, "failed": 1},
        )
        self.assertIsNotNone(updated)
        assert updated is not None
        self.assertEqual(updated["status"], "COMPLETED")
        self.assertEqual(updated["progress_pct"], 100)
        self.assertEqual(updated["report"]["working"], 3)

        execs = self.store.list_tool_executions(task_id=tid)
        self.assertEqual(len(execs), 1)
        self.assertEqual(execs[0]["tool_name"], "check_all_proxies")

        self.store.add_memory("task_outcome", "3 working proxies found", {"working": 3}, source_task_id=tid)
        memories = self.store.list_memories()
        self.assertEqual(len(memories), 1)
        self.assertIn("3 working", memories[0]["summary"])

        self.store.set_preference("last_target_url", "https://example.com")
        prefs = self.store.get_preferences()
        self.assertEqual(prefs["last_target_url"], "https://example.com")

        self.store.clear_memories()
        self.assertEqual(len(self.store.list_memories()), 0)


class AgentPlannerAndSafetyTests(unittest.TestCase):
    def test_english_and_hindi_natural_language_planning(self) -> None:
        cases = [
            ("Check all saved proxies", ["check_all_proxies", "list_proxies"]),
            ("Best proxy pick kro", ["auto_select_working_proxy"]),
            ("Show me the last failed sessions", ["get_agent_sessions", "get_agent_decisions_and_recoveries"]),
            ("Run the QA lab", ["run_qa_lab_staging", "get_qa_lab_summary"]),
            ("Stop everything", ["emergency_stop_all"]),
            ("Sab band kar do", ["emergency_stop_all"]),
            ("Explain the errors and fix recoverable problems", ["analyze_errors_and_recover"]),
            ("Check all website links and forms on https://example.com", ["inspect_website_links_and_forms"]),
            ("https://example.com website kholo or scroll kro", ["open_url", "scroll_down"]),
        ]
        for cmd, expected_tools in cases:
            plan = agent_planner.plan_with_rules(cmd)
            actual_tools = [s.tool_name for s in plan.steps]
            self.assertEqual(actual_tools, expected_tools, f"Mismatch for command: {cmd}")

    def test_destructive_confirmation_gating_and_secret_redaction(self) -> None:
        plan = agent_planner.plan_with_rules("clear all proxies")
        self.assertEqual(plan.steps[0].tool_name, "clear_all_proxies")
        self.assertTrue(plan.steps[0].requires_confirmation)

        needs_confirm, _ = agent_planner.is_destructive_tool("clear_all_proxies")
        self.assertTrue(needs_confirm)
        safe_confirm, _ = agent_planner.is_destructive_tool("check_all_proxies")
        self.assertFalse(safe_confirm)

        redacted_url = agent_planner.redact_ai_secrets(
            "Error calling https://generativelanguage.googleapis.com?key=AIzaSyExampleKeyValue1234567890",
            ["secret_lt_token"],
        )
        self.assertNotIn("AIzaSyExampleKeyValue1234567890", redacted_url)
        self.assertIn("key=***", redacted_url)

        redacted_bare = agent_planner.redact_ai_secrets("Token AIzaSyExampleKeyValue1234567890 rejected")
        self.assertNotIn("AIzaSyExampleKeyValue1234567890", redacted_bare)
        self.assertIn("REDACTED", redacted_bare)

    def test_error_classifier_categories(self) -> None:
        auth = agent_planner.classify_ai_error("API key not valid", 401)
        self.assertEqual(auth.category, "AUTH")
        self.assertFalse(auth.recoverable)

        quota = agent_planner.classify_ai_error("RESOURCE_EXHAUSTED quota exceeded", 429)
        self.assertEqual(quota.category, "QUOTA")
        self.assertTrue(quota.recoverable)

        policy = agent_planner.classify_ai_error("Policy blocked Adsterra selector")
        self.assertEqual(policy.category, "POLICY_BLOCKED")
        self.assertFalse(policy.recoverable)

    def test_gemini_tool_declarations_cover_all_modules(self) -> None:
        decls = agent_planner.build_tool_declarations()
        names = {d["name"] for d in decls}
        required = {
            "start_qa_session",
            "pause_qa_session",
            "stop_qa_session",
            "start_autonomous_agent",
            "emergency_stop_all",
            "check_all_proxies",
            "auto_select_working_proxy",
            "test_lambdatest_connection",
            "list_lambdatest_devices",
            "run_qa_lab_staging",
            "inspect_website_links_and_forms",
            "open_url",
            "wait",
            "wait_for_element",
            "scroll_down",
            "scroll_up",
            "scroll_to_element",
            "click",
            "double_click",
            "type_text",
            "fill_input",
            "press_key",
            "go_back",
            "go_forward",
            "refresh_page",
            "take_screenshot",
            "inspect_page",
            "get_current_url",
            "get_page_title",
            "extract_page_content",
            "find_links",
            "find_buttons",
            "close_browser",
            "analyze_errors_and_recover",
        }
        self.assertTrue(required.issubset(names), f"Missing: {required - names}")


if __name__ == "__main__":
    unittest.main()
