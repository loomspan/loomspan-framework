# Product-owned guidance installation implementation plan

## Overview

Implement `ai/thoughts/tickets/product-owned-guidance-installation.md` through the approved Full 5-Step Pipeline. Research is recorded in `ai/thoughts/research/2026-12-07-product-owned-guidance-installation.md`. Framework ships the directly installable docs skill. Cloud and Sidecar each own a host-managed installation workflow that selects their product guidance and the Framework docs named by their release POM.

## Current State Analysis

Framework's `agent-skills/loomspan-install/SKILL.md` is an instruction-only installer. `scripts/tests/test_install_distribution.py` deliberately protects this distribution model. Its fixture tests establish source integrity and describe a separate replay, but currently perform no host installation. The router and universal installer are included in `VERSIONED_SKILLS` in `scripts/loomspan_version.py`, Framework CI, release documentation, and Python test fixtures.

Cloud's canonical guidance lives at `platform/agent-skills/loomspan-console`. The exact six-file runtime bundle is independently validated and packaged by `platform/internal/agentskills/validate.go` and `platform/internal/buildtool/package.go`. The execution-engine starter is a direct dependency resolved through a local property in `execution-engine/pom.xml`. `platform/VERSION` owns the Cloud product version.

Sidecar's authoring bundle has independent product and Framework markers. `scripts/sidecar_version.py` and `scripts/test_agent_skills.py` validate those markers against the root POM. Its setup and upgrades documents consume the universal installer. The Sidecar-owned plan and test plan accompany this plan in its own repository and follow its `ai/commands`.

Remote read-only checks supplied by the orchestrator confirm published Framework tags beta.9 and beta.10 and Sidecar beta.4. Sidecar beta.4 depends on Framework beta.9. Cloud's origin currently advertises no tags. Use explicitly synthetic Cloud release sources for behavior verification and describe that publication limitation accurately.

## Desired End State

- Standalone Java users choose starter release `X` and install the complete `agent-skills/loomspan-docs` directory at Framework tag `vX` using their host's supported skill manager.
- `platform/agent-skills/loomspan-cloud-install/SKILL.md` owns Cloud installation. It accepts one Cloud product release, resolves its tag once, reads `platform/VERSION` and `execution-engine/pom.xml`, validates its Console bundle, and fetches exact Framework docs at installation time.
- `agent-skills/loomspan-sidecar-install/SKILL.md` owns Sidecar installation. It accepts one Sidecar product release, resolves its tag once, reads the root POM, validates its authoring bundle, and fetches exact Framework docs at installation time.
- A literal direct starter dependency or one literal property declared in the same POM is sufficient. Missing, duplicate, inherited, BOM-only, profile-only, chained, unresolved, or snapshot versions produce a source-specific failure.
- Each installer verifies `loomspan-docs`, Framework component `framework`, exact Framework version, and complete referenced resources before any host installation. It reports actual host results and partial failures accurately.
- Future Framework releases contain only the docs skill. Useful authoring and Java integration routing moves into that skill. Product-owned installation entry points are documented where users choose those products.

## Scope

The work covers skill distribution, installation instructions, metadata/version coordination, related release checks, fixtures, and owning consumer documents. Runtime Java, Console protocol behavior, shared producer fixtures, and SDK compatibility policy remain separate ticket scope.

## Skill-Authoring Documentation Impact

**Impact — Affected.** Authors change how they install and select documentation. The actual skill execution and Java API semantics retain their existing evidence.

- Update `agent-skills/loomspan-docs/SKILL.md` to retain the router's Framework authoring and Java integration orientation, progressive loading, and product responsibility boundaries. Route live runtime work to Cloud's guidance and Sidecar transport work to Sidecar's guidance without making either a standalone installation dependency.
- Update installer-related text in `README.md`, `docs/README.md`, `docs/setup.md`, `docs/console-setup.md`, and `docs/maintainers/releases.md`.
- Update version-alignment statements in the `skill-authoring` and `java-api` knowledge-set indexes if needed to make existing released-tag installation usable. Change only installation claims in those indexes.
- Keep the knowledge-set coverage tables for unchanged runtime semantics. Update a routing or coverage row only when its install entry changes.
- Evidence comes from shipped folder inventory, `loomspan_version.py`, official skill validation, resource-link checks, and actual fixture-host replay. Existing documentation and implementation are aligned about the old distribution. The ticket deliberately changes it.

## Contract and Compatibility Impact

| Surface | Impact and evidence | Treatment |
| --- | --- | --- |
| Application API | Java production types and the closed allowlist retain their current signatures. | Existing supported API remains the authority. Run the architecture test if implementation changes production Java types. |
| Supported SPI | The repository exposes no supported Java SPI. | Add no extension point. |
| Configuration and manifest contracts | Agent Skills folder names and installation routing change. Runtime skill YAML and application properties retain their existing contract. | Retire the Framework router and universal installer as explicitly required. Validate the remaining Framework manifest and new product installer manifests. |
| Persisted or serialized contracts | Host installation state uses the host's supported operations. | Respect host update consent and scope, and report partial outcomes. |
| Ephemeral diagnostic formats | Installation results gain source and failure details. Runtime diagnostics retain their formats. | Preserve complete diagnostic content and report actual observations. |
| Internal or accidentally exposed implementation | Python fixture inventory and release validation lists change. | Update all callers and remove obsolete fixtures atomically. |

The ticket explicitly authorizes retiring the two Framework skills. Consumer documentation and tests in all three repositories move together. The public Java surface delta is empty. No compatibility shim is needed. Java-to-Go protocol coordination is outside this change. No `Pipeline notes` exist. Existing release tags remain immutable, and product version, starter version, and runtime compatibility marker retain independent authorities.

## Implementation Approach

Preserve instruction-driven installation through each host's supported skill manager. Each owning installer is readable directly from its product repository and usable as an installed skill. Documents provide the source path and a concrete request such as installing Cloud or Sidecar release `X`. This lets the current installer inspect an earlier immutable product release even if that historical release predates the new installer folder. Published guidance and POM files always come from the chosen immutable release source.

Default to project scope, honor explicit supported scope, and use existing host authorization and update consent. A host lacking exact-source inspection or installation support returns a concrete limitation. Validate the complete selected set before writes. Do not require a second product choice, a user-provided Framework version, live service connection, or runtime compatibility discovery to install documentation. Cloud installs Console guidance plus docs. Sidecar installs Sidecar authoring plus docs. Installing the installer itself is optional.

Keep Cloud's six-file runtime validator and native package bundle focused on Console guidance. Add separate validation of the installer skill and include it in official schema checks, without injecting Framework docs into Cloud packages. Add the Sidecar installer to owning metadata and release checks, while preserving the authoring bundle's existing resource/client tests.

A new production Python resolver would introduce an executable runtime dependency and parallel installation mechanism. Current repository precedent supports instruction-driven ownership. To make that choice verifiable, add a test-only fixture host in each downstream repository and require actual workflow replay. Its simple operations expose immutable release sources, read/list complete files, copy an explicitly selected complete skill directory into temporary project installation state, and emit an ordered transcript. The host must not infer starter versions, select Framework tags, or synthesize expected decisions. The executing assistant follows the candidate installer and makes those decisions from files it actually reads. Automated tests validate fixture integrity and host mechanics. The fresh independent reviewer replays the workflow and checks installed files and transcripts. If that replay cannot be performed, Step 4 or 5 must report the missing required verification and the pipeline cannot complete on static assertions.

## Phase 1 — Framework distribution

- [x] Remove `agent-skills/loomspan` and `agent-skills/loomspan-install` and move useful Framework routing into `agent-skills/loomspan-docs/SKILL.md`.
- [x] Narrow `VERSIONED_SKILLS` and its temporary repository fixtures to docs. Keep coordinated `set`, `check`, and `tag` behavior.
- [x] Update `.github/workflows/framework-ci.yml`, release instructions, and the workflow contract tests for the shipped skill inventory.
- [x] Replace universal-installer fixture scenarios with standalone docs installation cases. Remove obsolete downstream, snapshot, SDK, and router requirements from Framework's owning fixture suite.
- [x] Update the owning Framework docs named above and retain complete self-contained docs resources.

Automated gates are `python scripts/loomspan_version.py check`, `python -m unittest discover scripts/tests -v`, and `uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-docs`. Standalone replay must install complete docs from an exact Framework release source using no downstream repository.

## Phase 2 — Cloud installation ownership

- [x] Add `platform/agent-skills/loomspan-cloud-install/SKILL.md` with product component/version markers, release source selection, direct POM dependency resolution, full preflight, host install, and outcome reporting.
- [x] Add product-owned fixtures and a test-only replay host under `platform/agent-skills/loomspan-cloud-install/` or a neighboring dedicated test directory. Keep test machinery outside the published installer folder where appropriate.
- [x] Extend `platform/internal/agentskills` and `platform/internal/buildtool/projectdeclarations_test.go` only as needed to validate the new instruction-only manifest and release workflow declaration. Preserve the runtime bundle inventory and package behavior.
- [x] Add official installer validation to `.github/workflows/console-ci.yml` and `console-release.yml`.
- [x] Update `platform/README.md` installation guidance and any owning root documentation locator. Include the exact execution-engine POM path and the single Cloud product choice.

Automated gates are `go test ./internal/agentskills ./internal/buildtool` from `platform` and official validation of both Console and installer skills using the existing pinned validator. Run test-only fixture-host integrity/mechanics tests with the implementation's documented exact command. Replay differing product/Framework versions and failures before completion.

## Phase 3 — Sidecar installation ownership

Follow the Sidecar-owned plan `ai/thoughts/plans/2026-12-07-product-owned-guidance-installation.md` and its testing companion. Add the instruction-only installer, integrate metadata/version validation, add release-only fixture-host replay, and replace universal installation references in setup, upgrades, and authoring guidance. Keep the current snapshot development metadata valid while rejecting snapshot installation requests. This ticket does not require a product or starter version bump.

Automated gates include Sidecar version consistency, version tests, agent-skill tests, bundled client tests, and the new fixture-host tests. Existing immutable Sidecar beta.4 and Framework beta.9 sources establish a real differing-version case.

## Phase 4 — Integrated verification and independent review

- [x] Map all acceptance criteria to observed executable evidence, using the testing plan.
- [x] Record implementation results, exact commands, fixture-host transcripts, installed file inventories, and any limitations in owning process artifacts.
- [x] Run fresh Step 5 against the ticket, plans, current implementation, and complete changed files. Repeated review follows the pipeline's fix/review rules.
- [x] The final fresh reviewer independently performs sufficient installer replay and verifies post-install bytes and metadata. Prior transcripts alone cannot certify the final candidate.
- [x] Apply the reviewed downstream changes from writable clones to the original checkouts with scoped escalation, confirm exact diff equivalence and all baseline heads, then create the requested local commit in each repository after successful completion.

## Testing Strategy

The companion testing plan defines red tests, fixture data, actual replay, focused automated suites, and acceptance traceability. Test-only host code receives direct source locations and operates only inside temporary fixture state. It preserves source bytes and diagnostic content. It never performs real host, user, or global installation.

## Risks and Recovery

Instruction-following correctness needs observed replay. Fixture integrity alone cannot establish it. Source mismatch must stop before any install call. A later host failure may leave partial results, which must be reported without inventing transactional behavior. Existing host installations require their ordinary consent and scope rules.

All original worktrees were clean before this ticket. Preserve pre-existing local commits and immutable tags. Downstream originals are sandbox read-only, so implementation uses exact-head writable clones. Commits and application to originals require the orchestrator's scoped filesystem escalation. Failure of that operation must be reported separately from implementation verification.

## References

- `ai/thoughts/framework-feature-design-lens.md`
- `ai/commands/shared/automation-protocol.md`
- `ai/commands/shared/loomspan-docs-protocol.md`
- `scripts/tests/fixtures/skill-install/README.md`
- Cloud `platform/internal/agentskills/validate.go`
- Sidecar `AGENTS.md`, `ai/commands/2_create_plan.md`, `ai/commands/3_testing_plan.md`, and `ai/thoughts/design-lens.md`
