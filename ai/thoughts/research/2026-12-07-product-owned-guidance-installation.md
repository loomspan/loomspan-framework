---
date: 2026-12-07T22:51:16-08:00
researcher: Codex
git_commit: c509f9d5e8024a051c334b0e8d4714ecd04af465
branch: main
repository: loomspan-framework
topic: Product-owned guidance installation
tags: [research, agent-skills, releases, cloud, sidecar]
status: complete
last_updated: 2026-12-07
last_updated_by: Codex
---

# Product-owned guidance installation research

## Research question

Map the current guidance installation, release validation, and consuming documentation in Framework, Cloud, and Sidecar for `ai/thoughts/tickets/product-owned-guidance-installation.md`.

## Summary

Framework currently ships three skill folders and an instruction-only universal installation workflow. Cloud ships a validated six-file Console guidance bundle and packages it in native archives. Sidecar ships its own self-contained authoring bundle. The universal workflow currently resolves the downstream Framework dependency and selects the product bundles. Its fixture suite combines source integrity assertions with a documented simulated-host replay procedure.

Framework release tags `v1.0.0-beta.9` and `v1.0.0-beta.10` already contain `agent-skills/loomspan-docs/SKILL.md` with the expected name, Framework component, and exact release version. Sidecar tag `v1.0.0-beta.4` declares Framework `1.0.0-beta.9`. Cloud's present execution-engine POM declares Framework `1.0.0-beta.10` through a local property.

## Checkout context

- Framework started at `c509f9d5e8024a051c334b0e8d4714ecd04af465` on `main`, one commit ahead of origin. That local commit contains the ticket and `.gitignore` changes.
- Cloud is `C:/opendev/code/loomspan-cloud` at `1b71ec5520869a491c0cd5d12ea33da2b510b91d`, one commit ahead of origin. Its existing commit concerns published starter and pinned build inputs.
- Sidecar is `C:/opendev/code/loomspan-sidecar` at `e00b5c07e4613682811c62dc031deda51b68d60c`, two commits ahead of origin. Those commits contain historical artifact cleanup and Cloud Console setup documentation.
- All three worktrees were clean at triage. Framework now has the approved pipeline choice recorded in the ticket. No downstream files were edited during research.
- The developer approved the Full 5-Step Pipeline and requested a local commit in every repository after success.

## Framework sources and installation behavior

- `agent-skills/loomspan-install/SKILL.md` is the complete installer. `scripts/tests/test_install_distribution.py:9` explicitly asserts that its only file is `SKILL.md`. It uses the host's exact-source inspection and skill manager, defaults to project scope, preflights the complete set, and reports actual partial host results.
- The workflow currently selects Framework router and docs plus an independently chosen Console. Sidecar users additionally select Sidecar authoring. Its snapshot and optional SDK branches are part of the present universal workflow.
- Its bounded dependency rule is one direct `ai.loomspan:loomspan-spring-boot-starter` dependency with a literal version or one literal property in the same POM. It identifies unsupported inherited/BOM/profile/chained resolutions. The present instructions also allow a supplied unresolved version and snapshots. The ticket establishes a different release-only downstream contract.
- `agent-skills/loomspan/SKILL.md:12` routes skill semantics and embedded Java work to docs, runtime evidence to Console, Sidecar authoring to Sidecar, application integration to SDK guidance when available, and installation to the universal installer. Its final paragraph distinguishes application execution, callbacks, management tokens, execution JWTs, and independently authorized application endpoints.
- `agent-skills/loomspan-docs/SKILL.md:21` already owns `skill-authoring` and `java-api` knowledge sets and progressive topic loading. It currently refers back to the universal installer for separate Console installation.
- `scripts/loomspan_version.py:17` lists all three skill manifests in `VERSIONED_SKILLS`. Its `check`, `set`, and `tag` commands rely on that tuple. `scripts/tests/test_loomspan_version.py:34` supplies three-skill temporary repository fixtures and targets the router for a metadata-drift assertion.
- `.github/workflows/framework-ci.yml:44` validates all three folders with the pinned official validator, then runs the coordinated version check and all Python tests. `scripts/tests/test_framework_verification_contract.py:32` asserts the same list.
- `.github/workflows/publish.yml:30` runs the coordinated check and all Python tests before Maven verification. `docs/maintainers/releases.md:30` documents official validation of all three skills as release preflight.

## Framework fixtures and consumers

- `scripts/tests/test_skill_install_contract.py` inventories all three skills and validates synthetic Framework, Cloud, Sidecar, package, and SDK source metadata. Its Cloud cases include a snapshot build ref resolved to a commit and a digest-verified Framework POM.
- `scripts/tests/fixtures/skill-install/README.md` defines simulated host operations, source overrides, missing files, metadata mismatches, scope/authorization failures, and ordered proposed operations. `scenarios.json` contains prompts and inputs. `expected.json` supplies a reviewer rubric. There is no automated model replay runner in `scripts/`.
- The Python test calls itself source and fixture integrity and states that Markdown decisions require a separate replay. Passing this test alone does not establish an installer following the workflow made the required choices.
- Installer consumers include `README.md:52`, `docs/README.md:18` and `:50`, `docs/setup.md:46` and `:75`, `docs/console-setup.md:74`, and `docs/maintainers/releases.md:30`. The docs skill itself also consumes the retired name.
- `scripts/tests/test_framework_authoring_contract.py:59` validates installed docs' resource links remain inside the bundle. Existing docs references retain Framework authoring and Java integration guidance independently of the router.

## Cloud ownership and validation

- `execution-engine/pom.xml:18` defines `loomspan.version` as `1.0.0-beta.10`. The direct dependency at `:24` references `${loomspan.version}`. The execution engine project version is independently `0.1.0-SNAPSHOT`.
- `platform/VERSION` currently contains `1.0.0-beta.10`. `platform/internal/buildtool/productversion.go` validates this product marker and its matching release tag independently from Framework compatibility.
- `platform/agent-skills/loomspan-console/SKILL.md` declares `name: loomspan-console`, component `console`, and the Cloud product version. It routes live MCP investigation to five local reference documents.
- `platform/internal/agentskills/validate.go:20` defines the exact six-file runtime bundle. `ValidateRuntimeDebugging` checks folder/name, metadata/version, ordinary files, complete resources, link structure, size, and UTF-8. Its package layout is deliberately specific to this bundle.
- `platform/internal/buildtool/package.go:111` validates that bundle and copies those same six files to archive `skills/loomspan-console/`. Framework docs are absent from this package assembly path.
- `platform/internal/buildtool/pipeline.go:61` includes a runtime skill validation phase in normal verification/build modes. `platform/internal/buildtool/projectdeclarations_test.go` asserts official skill validation in CI and release workflows and checks the installation documentation.
- `.github/workflows/console-ci.yml:89` and `console-release.yml:37` validate the Console skill using the pinned official validator. Native package verification has its own workflow and Framework input preparation.
- `platform/README.md:153` describes the packaged bundle, owning source path and product version. Its installation section begins at `:683` and documents explicit copying/linking through supported host installation and separate MCP configuration.
- No local Cloud tags were listed. Research did not fetch remote refs or claim a published Cloud release exists. The immutable tag-based installer behavior can be exercised with synthetic published-release sources, as the existing Framework replay fixtures already do.

## Sidecar ownership and validation

- Root `pom.xml:9` declares Sidecar `1.0.0-beta.5-SNAPSHOT`. Its local `loomspan.version` property at `:17` is `1.0.0-beta.10-SNAPSHOT`, and its direct starter dependency at `:45` references that property.
- `agent-skills/loomspan-sidecar-authoring/SKILL.md:6` declares Sidecar and Framework markers independently. The bundle contains references, examples, and a Python management client. The skill currently names the universal installer for source selection.
- `scripts/test_agent_skills.py:23` resolves the root POM's direct starter dependency and its local property, then validates bundle metadata and contained resources. It tests copied bundles outside the repository, invalid markers/versions/resources, and detached client behavior.
- `scripts/sidecar_version.py:10` targets only the authoring skill. Its `check` asserts product and Framework markers against the POM. `set` changes product markers without changing the dependency. `tag` rejects snapshot Sidecar and Framework versions. Its temporary-repository tests copy only the POM and the current one-skill constant.
- `.github/workflows/ci.yml:20` runs version checks, version tests, bundle tests and bundled client tests before Maven verification and image checks.
- `docs/setup.md:86` and `docs/upgrades.md:19` currently send installation to Framework's workflow. Setup requests the router, docs, Sidecar guidance and separately chosen Console. The authoring skill also consumes the universal name. `docs/console-setup.md:51` already points to Cloud's owning Console folder.
- `git show v1.0.0-beta.4:pom.xml` establishes product `1.0.0-beta.4` and dependency `1.0.0-beta.9`. Its authoring manifest carries those same distinct markers. Existing tags remain immutable.

## Evidence and scope classification

The affected behavior is skill distribution, metadata, source selection, release validation, and consumer installation guidance. Research found no Java runtime, supported Application API, Supported SPI, runtime configuration/manifest syntax, persisted runtime data, trace format, or producer/consumer protocol change required by the ticket. Existing repository policies keep supported Java API closed and prohibit accidental extension contracts.

The checked-out docs skill was consulted as the version-aligned documentation router, with both knowledge-set indexes inspected. No authoring execution semantics change is part of this ticket. Its installation and product-routing text is directly affected. The universal installer, current fixture assertions, and consumer docs agree about the current three-skill Framework distribution, classified **aligned**. The ticket deliberately changes that distribution and removes snapshot installation from downstream scope. No possible Framework runtime defect was found or inferred.

## Verification entry points

- Framework `python scripts/loomspan_version.py check`, `python -m unittest discover scripts/tests -v`, and `uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-docs` exercise coordinated metadata, Python contracts, and the official skill schema.
- Cloud uses `go test ./internal/agentskills ./internal/buildtool` from `platform` for bundle and packaging contracts. Its documented full verification is `go test ./...` and `go run ./internal/buildtool verify`. Installer behavior remains instruction-driven in the current implementation.
- Sidecar uses `python scripts/sidecar_version.py check`, `python -m unittest discover -s scripts -p 'test_sidecar_version.py' -v`, `python -m unittest discover -s scripts -p 'test_agent_skills.py' -v`, and bundled client tests. Java public-surface checks apply if production Java types change.
- No tests were run during research. The metadata helper `bash ai/scripts/spec_metadata.sh` was attempted through Git Bash and failed before execution with an MSYS named-object access denial. Git hashes, branch, repository, and local date were collected through native Git and PowerShell instead.

## Historical context and open questions

The current ticket settles ownership and explicitly preserves existing release tags. Existing universal fixtures document previous snapshot, Console choice, SDK, and router behavior. They establish current behavior only and do not broaden this ticket's scope. Sidecar's design lens requires direct replacement of obsolete contracts and proportional implementation without legacy adapters.

Planning must select the product-owned installer folder names and decide how each repository records instruction-following verification. The existing instruction-only installer and synthetic replay convention provide evidence for that decision. No developer-only product decision is outstanding from research.
