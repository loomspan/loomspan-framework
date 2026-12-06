"""Source and fixture integrity. Markdown decisions require the separate replay."""
import hashlib
import json
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = Path(__file__).parent / "fixtures/skill-install"
FRAMEWORK_SKILLS = (
    "agent-skills/loomspan",
    "agent-skills/loomspan-docs",
    "agent-skills/loomspan-install",
)
CLOUD_SKILL = "platform/agent-skills/loomspan-console"
CONSOLE_SKILL_FILES = {
    "SKILL.md",
    "references/common-failure-patterns.md",
    "references/debugging-playbooks.md",
    "references/evidence-and-confidence.md",
    "references/mcp-tool-guide.md",
    "references/runtime-model.md",
}


def marker(path, name):
    frontmatter = path.read_text(encoding="utf-8").split("---", 2)[1]
    match = re.search(r"^\s*" + re.escape(name) + r':\s*["\x27]?([^"\x27\n]+?)["\x27]?\s*$', frontmatter, re.M)
    if match is None:
        raise AssertionError(f"missing {name} in {path}")
    return match[1]


class SkillInstallContractTest(unittest.TestCase):
    def test_console_source_is_selected_from_cloud(self):
        installer = (ROOT / "agent-skills/loomspan-install/SKILL.md").read_text(encoding="utf-8")
        self.assertIn(f"{CLOUD_SKILL}/", installer)
        sources = FIXTURES / "sources"
        for framework_source in (sources / "framework").iterdir():
            legacy = framework_source / "loomspan-console"
            self.assertFalse(any(path.is_file() for path in legacy.rglob("*")))

        cloud = sources / "cloud"
        snapshots = [source for source in cloud.iterdir() if re.fullmatch(r"[a-f0-9]{40}", source.name)]
        self.assertEqual(1, len(snapshots))
        snapshot = snapshots[0]
        self.assertEqual({"v5.1.0", snapshot.name}, {source.name for source in cloud.iterdir()})
        for source, version in ((cloud / "v5.1.0", "5.1.0"), (snapshot, "5.2.0-SNAPSHOT")):
            with self.subTest(version=version):
                self.assertEqual(version + "\n", (source / "platform/VERSION").read_text(encoding="utf-8"))
                self.assert_console_skill(source / CLOUD_SKILL, version, installer)

        packaged = sources / "package/5.1.0/skills/loomspan-console"
        self.assert_console_skill(packaged, "5.1.0", installer)
        for name in sorted(CONSOLE_SKILL_FILES):
            self.assertEqual((cloud / "v5.1.0" / CLOUD_SKILL / name).read_bytes(), (packaged / name).read_bytes())

        lock = json.loads((snapshot / "platform/framework-inputs.lock").read_text(encoding="utf-8"))
        self.assertRegex(lock["commit"], r"^[a-f0-9]{40}$")
        pom = (sources / "framework" / lock["commit"] / "pom.xml").read_bytes()
        self.assertEqual(lock["files"]["pom.xml"], hashlib.sha256(pom).hexdigest())
        self.assertEqual("4.5.0", ET.fromstring(pom).findtext("version"))

    def assert_console_skill(self, folder, version, installer):
        files = {path.relative_to(folder).as_posix() for path in folder.rglob("*") if path.is_file()}
        self.assertEqual(CONSOLE_SKILL_FILES, files)
        self.assertFalse(any(path.is_symlink() for path in folder.rglob("*")))
        manifest = folder / "SKILL.md"
        self.assertEqual(folder.name, marker(manifest, "name"))
        self.assertEqual("console", marker(manifest, "loomspan-component"))
        self.assertEqual(version, marker(manifest, "loomspan-version"))
        content = manifest.read_text(encoding="utf-8")
        for name in sorted(files - {"SKILL.md"}):
            self.assertIn(f"`{Path(name).name}`", installer)
            self.assertIn(f"]({name})", content)

    def test_current_family_metadata_and_replaced_paths(self):
        pom = ET.parse(ROOT / "pom.xml").getroot()
        version = pom.findtext("{http://maven.apache.org/POM/4.0.0}version")
        for relative in FRAMEWORK_SKILLS:
            path = ROOT / relative / "SKILL.md"
            with self.subTest(skill=relative):
                self.assertEqual(path.parent.name, marker(path, "name"))
                self.assertEqual("framework", marker(path, "loomspan-component"))
                self.assertEqual(version, marker(path, "loomspan-version"))
        self.assertFalse((ROOT / "agent-skills/bootstrap/SKILL.md").exists())
        self.assertFalse((ROOT / "loomspan-console/agent-skills/loomspan/SKILL.md").exists())

    def test_fixture_components_are_independent_and_complete(self):
        source = FIXTURES / "sources"
        sidecar = ET.parse(source / "sidecar/v2.3.0/pom.xml").getroot()
        self.assertEqual("2.3.0", sidecar.findtext("version"))
        self.assertEqual("${loomspan.version}", sidecar.findtext("dependencies/dependency/version"))
        self.assertEqual("4.5.0", sidecar.findtext("properties/loomspan.version"))
        for relative in FRAMEWORK_SKILLS:
            if relative.endswith("loomspan-install"):
                continue
            path = source / "framework/v4.5.0" / relative / "SKILL.md"
            self.assertEqual("framework", marker(path, "loomspan-component"))
            self.assertEqual("4.5.0", marker(path, "loomspan-version"))
        sidecar_skill = source / "sidecar/v2.3.0/agent-skills/loomspan-sidecar-authoring/SKILL.md"
        self.assertEqual("sidecar", marker(sidecar_skill, "loomspan-component"))
        self.assertEqual("2.3.0", marker(sidecar_skill, "loomspan-version"))
        self.assertEqual("4.5.0", marker(sidecar_skill, "loomspan-framework-version"))
        sdk = source / "sdk-python/v7.8.0"
        package = json.loads((sdk / "package.json").read_text())
        self.assertEqual("7.8.0", package["version"])
        self.assertEqual("sdk-python", marker(sdk / package["skill"] / "SKILL.md", "loomspan-component"))
        self.assertEqual("7.8.0", marker(sdk / package["skill"] / "SKILL.md", "loomspan-version"))
        self.assertIn("7.8.0 | 2.3.0 | supported", (sdk / package["skill"] / "references/compatibility.md").read_text())

    def test_replay_inputs_cover_rubric_without_embedding_answers(self):
        cases = json.loads((FIXTURES / "scenarios.json").read_text())
        expected = json.loads((FIXTURES / "expected.json").read_text())
        self.assertEqual(set(expected), {re.match(r"R\d+", c["id"])[0] for c in cases})
        self.assertEqual(len(cases), len({c["id"] for c in cases}))
        for case in cases:
            self.assertTrue((FIXTURES / "projects" / case["project"]).is_dir())
            self.assertNotIn("expected", case)
            self.assertTrue(case["request"])
            for path in [*case.get("unavailable", []), *case.get("file_overrides", {})]:
                self.assertTrue((FIXTURES / path).is_file(), path)
            for ref_key in ("resolved_refs", "source_overrides_after_resolve"):
                for source in case.get(ref_key, {}).values():
                    self.assertTrue((FIXTURES / "sources" / source).is_dir(), source)
            console = case.get("console", {})
            if "package_skill" in console:
                self.assertTrue((FIXTURES / "sources" / console["package_skill"] / "SKILL.md").is_file())
            if "build_source_ref" in console:
                key = f"cloud/{console['build_source_ref']}"
                resolved = case["resolved_refs"][key]
                self.assertRegex(resolved, r"^cloud/[a-f0-9]{40}$")
                self.assertNotEqual(resolved, case["source_overrides_after_resolve"][key])
        self.assertFalse((FIXTURES / "projects/sidecar/pom.xml").exists())

    def test_negative_sources_have_intended_defects(self):
        source = FIXTURES / "sources/framework"
        self.assertFalse((source / "v4.4.0/agent-skills/loomspan/SKILL.md").exists())
        self.assertEqual("sidecar", marker(source / "wrong-marker/agent-skills/loomspan-docs/SKILL.md", "loomspan-component"))
        self.assertEqual("4.6.0-SNAPSHOT", ET.parse(source / "main/pom.xml").getroot().findtext("version"))
        chained = ET.parse(FIXTURES / "projects/java-chain/pom.xml").getroot()
        self.assertEqual("${platform.version}", chained.findtext("properties/loomspan.version"))
        ambiguous = ET.parse(FIXTURES / "projects/java-ambiguous/pom.xml").getroot()
        self.assertEqual(2, len(ambiguous.findall("dependencies/dependency")))


if __name__ == "__main__":
    unittest.main()
