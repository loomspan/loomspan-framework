from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[2]


class InstallDistributionTest(unittest.TestCase):
    def test_docs_identity_and_release_installation_recipe(self):
        manifest = (ROOT / "agent-skills/loomspan-docs/SKILL.md").read_text(encoding="utf-8")
        self.assertIn("name: loomspan-docs", manifest)
        self.assertIn("loomspan-component: framework", manifest)
        setup = (ROOT / "docs/setup.md").read_text(encoding="utf-8")
        for required in ("tag `vX`", "complete", "loomspan-version: X", "project scope"):
            self.assertIn(required, setup)

    def test_framework_ships_only_docs(self):
        skills = {folder.name for folder in (ROOT / "agent-skills").iterdir()
                  if (folder / "SKILL.md").is_file()}
        self.assertEqual({"loomspan-docs"}, skills)


if __name__ == "__main__":
    unittest.main()
