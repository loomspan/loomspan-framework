import re
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[2]
DOCS_SKILL = ROOT / "agent-skills/loomspan-docs"
LINK = re.compile(r"\[[^\]]+\]\(([^)]+)\)")


class FrameworkAuthoringContractTest(unittest.TestCase):
    def assert_contains(self, path: Path, *phrases: str) -> None:
        content = path.read_text(encoding="utf-8")
        for phrase in phrases:
            self.assertIn(phrase, content, f"{path} is missing {phrase!r}")

    def test_skill_authoring_routes_to_trace_debugging(self) -> None:
        authoring = DOCS_SKILL / "references/skill-authoring"
        self.assert_contains(
            authoring / "README.md", "traces-and-debugging.md", "packaged Agent Skill"
        )
        topic = authoring / "traces-and-debugging.md"
        self.assert_contains(
            topic, "loomspan", "fourteen", "LOOMSPAN_query_trace_plans", "tools/list",
            "defense in depth", "Omitted `pageSize` defaults to 64",
            "omits duration, assignment, usage, identity detail, and outcome",
        )
        content = topic.read_text(encoding="utf-8")
        for retired in (
            "loomspan.runtime-status.v1", "loomspan.trace-inspection.v1", "all twelve",
            "MCP plan presentation remains deferred", "bounded active path",
            "capability manifest fixtures", "narrowed `PLAN_CREATED`/`PLAN_UPDATED` descriptor",
        ):
            self.assertNotIn(retired, content, f"{topic} uses retired guidance {retired!r}")

    def test_java_api_guidance_preserves_supported_boundaries(self) -> None:
        self.assert_contains(
            DOCS_SKILL / "SKILL.md",
            "`java-api`", "references/java-api/README.md", "compatibility-and-boundaries.md",
        )
        java_api = DOCS_SKILL / "references/java-api"
        self.assert_contains(
            java_api / "README.md",
            "SkillTemplate", "SkillExecutionView", "SkillExecutionEvent", "SkillMethod",
            "SkillParam", "SkillException", "SkillInputValidationException", "SkillInputValidationIssue",
            "SkillExecutor", "SkillExecutorInvocation", "RecoverableSkillException",
            "SkillInvocationHandoff", "AdmittedSkillInvocation", "SkillReloader", "SkillDocument",
            "SkillValidationResult", "SkillValidationIssue", "ValidatedSkill", "PreparedSkillUpdate",
            "ExecutionConfiguration", "SkillReloadException", "SkillCatalog", "SkillDescriptor",
            "SkillKind", "NamespaceVisibility", "thirty", "ExecutorDiagnostics",
            "ai.loomspan.api.extensions.v1", "PlannerInabilityException",
            "LoomspanPublicSurfaceArchitectureTest", "No supported Java SPI",
        )
        self.assert_contains(
            java_api / "invocation.md", "single-use", "captured identity",
            "remaining single framework budget", "idempotent release",
        )

    def test_installable_docs_links_stay_within_the_skill(self) -> None:
        legacy = ROOT / "ai/skill-authoring"
        self.assertFalse(legacy.exists() or legacy.is_symlink(), f"{legacy} still exists")
        skill = DOCS_SKILL.resolve()
        for document in skill.rglob("*.md"):
            for link in LINK.findall(document.read_text(encoding="utf-8")):
                target = link.split("#", 1)[0]
                if not target or target.startswith(("http://", "https://", "mailto:")):
                    continue
                resolved = (document.parent / target).resolve()
                self.assertTrue(
                    resolved.is_relative_to(skill), f"{document} links outside the skill: {link}"
                )
                self.assertTrue(resolved.exists(), f"{document} has unresolved local link {link}")
