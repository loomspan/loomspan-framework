from pathlib import Path
import re
import tomllib
import unittest


ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github/workflows"
JSLT_SETUP = "run: ./ai/scripts/install-jslt.ps1"


class FrameworkVerificationContractTest(unittest.TestCase):
    def test_duplicate_console_and_workflows_are_retired(self) -> None:
        for path in (
            ROOT / "loomspan-console",
            WORKFLOWS / "console-ci.yml",
            WORKFLOWS / "console-release.yml",
        ):
            with self.subTest(path=path.relative_to(ROOT)):
                self.assertFalse(path.exists())

    def test_framework_ci_runs_root_verification_with_pinned_tools(self) -> None:
        workflow = (WORKFLOWS / "framework-ci.yml").read_text(encoding="utf-8")
        for required in (
            "\n  pull_request:\n", "\n  push:\n    branches: [main]\n",
            "\npermissions:\n  contents: read\n", 'java-version: "21"',
            'python-version: "3.13"', "python -m pip install uv==0.11.7",
            "python scripts/loomspan_version.py check",
            "python -m unittest discover scripts/tests -v",
        ):
            self.assertIn(required, workflow)
        for skill in ("loomspan", "loomspan-docs", "loomspan-install"):
            self.assertIn(
                f"uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/{skill}\n",
                workflow,
            )
        self.assertNotIn("pull_request_target", workflow)
        self.assertNotIn("loomspan-console", workflow)
        self.assertNotIn("working-directory:", workflow)
        self.assertNotIn("contents: write", workflow)
        java_test = "run: ./mvnw --batch-mode --no-transfer-progress test"
        self.assertLess(workflow.index(JSLT_SETUP), workflow.index(java_test))
        for line in re.findall(r"(?m)^\s*- uses: (.+)$", workflow):
            self.assertRegex(line, r"^[^@]+@[0-9a-f]{40} # v\d+$")

    def test_root_skill_validator_locks_the_reviewed_upstream_revision(self) -> None:
        project = ROOT / "skills-ref-validation"
        manifest = tomllib.loads((project / "pyproject.toml").read_text(encoding="utf-8"))
        lock = tomllib.loads((project / "uv.lock").read_text(encoding="utf-8"))
        source = manifest["tool"]["uv"]["sources"]["skills-ref"]
        revision = "69ef37e9424c0a7ea9dd2293b559e43ec8176379"
        self.assertEqual(source, {
            "git": "https://github.com/agentskills/agentskills.git",
            "rev": revision,
            "subdirectory": "skills-ref",
        })
        locked, = [package for package in lock["package"] if package["name"] == "skills-ref"]
        self.assertEqual(
            locked["source"]["git"],
            f"{source['git']}?subdirectory=skills-ref&rev={revision}#{revision}",
        )

    def test_maven_workflow_keeps_root_preflight_a_separate_release_gate(self) -> None:
        workflow = (WORKFLOWS / "publish.yml").read_text(encoding="utf-8")
        verify, upload = workflow.split("\n  upload:\n", 1)
        self.assertNotIn("loomspan-console", workflow)
        self.assertIn("\n  workflow_dispatch:", verify)
        for required in (
            "python scripts/loomspan_version.py check",
            "python -m unittest discover scripts/tests -v",
            "if \"SNAPSHOT\" in version.upper():",
            'if os.environ["GITHUB_REF"] != f"refs/tags/v{version}":',
            JSLT_SETUP,
            "./mvnw --batch-mode --no-transfer-progress clean verify",
            "./mvnw --batch-mode --no-transfer-progress -Prelease -DskipTests -Dgpg.skip=true verify",
        ):
            self.assertIn(required, verify)
        self.assertNotIn("${{ secrets.", verify)
        self.assertNotIn(" deploy\n", verify)
        self.assertIn("needs: verify", upload)
        self.assertIn("if: github.event_name == 'push' && startsWith(github.ref, 'refs/tags/v')", upload)
        self.assertIn("./mvnw --batch-mode --no-transfer-progress -Prelease -DskipTests deploy", upload)
