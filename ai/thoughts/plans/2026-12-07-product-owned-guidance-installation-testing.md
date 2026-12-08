# Product-owned guidance installation testing plan

## Change Summary

Framework ships docs directly. Cloud and Sidecar each select exact Framework docs from their own release POM. Verification covers distribution, source selection, source validation, host operations, and failure reporting.

## Impacted Areas and Risks

| Area | Risk | Evidence |
| --- | --- | --- |
| Framework distribution | Release checks still require retired skills. | Coordinated version tests, official validation, shipped inventory, and standalone replay. |
| Downstream selection | Product version is incorrectly reused as Framework version. | Actual installer replay with distinct product/starter releases and logged POM reads. |
| POM resolution | Unsupported version input is guessed or treated as published. | Literal/property success and unresolved/snapshot failure replay. |
| Framework source | Missing or wrong docs are installed. | Missing skill and name/component/version mismatch replay with zero host writes. |
| Host state | Preflight is incomplete or partial results are misreported. | Actual temporary filesystem installs, ordered operation transcripts, installed byte inventory, and one injected host failure. |
| Documentation | Universal installer references survive in owning recipes. | Focused source assertions and review of all owning install paths. |

## Existing Coverage and Environment

Framework Python tests cover coordinated versioning, docs resource links, workflow declarations, and synthetic fixture integrity. Cloud Go tests cover Console's exact bundle and packaging declarations. Sidecar Python tests cover owning markers, version commands, detached bundles, resources, and the bundled client. Existing universal replay describes simulated calls and prohibits installation, so its static test suite does not prove the new installer outcomes.

All new routine tests use local synthetic sources and temporary project installations. An independent replay must use actual candidate instructions and actual source reads through the fixture host. Keep expected rubrics separate from replay inputs until observations are captured. No credentials, live service, or user/global installations are required. Official validation may require the existing pinned environment or network access. Record unavailable checks accurately.

## Failing Test First

1. Framework's `test_install_distribution.py` should first assert the shipped Framework skill inventory contains only `loomspan-docs`. It fails on the current router and universal installer folders.
2. Each owning downstream skill validation test should first require its new installer manifest with the correct name and owning version. It fails while that folder is absent.
3. Each downstream replay's first acceptance case requests one released product version with a different Framework version. It initially cannot run the absent product installer. After implementation, the actual candidate workflow must inspect the correct POM, read the exact Framework docs, and perform temporary host installs.

## Tests to Add or Update

### Framework distribution and release alignment

Update `scripts/tests/test_install_distribution.py`, `test_skill_install_contract.py`, `test_loomspan_version.py`, and `test_framework_verification_contract.py`. Cover docs-only shipping, matching marker checks, coordinated version round trips, official validation declarations, absence of retired skill folders, and bundled resource completeness. Narrow `scripts/tests/fixtures/skill-install` to standalone sources and host outcomes. Keep runtime authoring/API tests and their existing supported behavior.

The standalone actual replay selects a Framework release, validates `loomspan-docs`/`framework`/exact version, installs the complete folder into temporary project state, and compares the installed inventory and bytes to the selected source. Its read transcript must contain Framework alone. Missing or mismatched exact docs must leave install state empty.

### Downstream test-only host

Create a small fixture host and documented commands in each downstream repository. Suggested operations are initialize case, resolve exact release, read/list source, install complete source folder, and inspect/report state. Operations persist their transcript and copy selected files into a temporary `installed` tree. Fixture handling supports unavailable files and literal metadata overrides. Host installation can be configured to fail on one call to verify partial-result reporting.

The host has no product-to-Framework selection algorithm and no expected-answer input. It must not run a hidden mirror of the workflow. Its automated tests prove source isolation, immutable-source reads, complete byte-preserving copies, transcript recording, and failure injection. They separately validate fixture manifests, POM shape, resources, and expected-outcome rubrics. The instructions are exercised by the implementation assistant and then again by the fresh independent reviewer. Each replay records candidate manifest hash, input source identifiers, ordered reads and host calls, installed inventory/hashes, and observed result. The reviewer compares expected outcomes only after recording observations.

### Required downstream replay matrix

Run the following against both actual owning installers. Reuse one base released product source with a product version distinct from Framework. For each case, inspect the actual selected POM and docs manifest before deciding what to install.

| Case | Source input | Required observation |
| --- | --- | --- |
| Literal | Direct starter version literal `X`, product version `P` differs. | Exactly owning product guidance at `vP` and Framework docs at `vX` installed. |
| Local property | Direct starter version `${loomspan.version}`, literal property `X`. | Identical correct selection with logged local property read. |
| Missing docs | `agent-skills/loomspan-docs/SKILL.md` unavailable at `vX`. | Error identifies Framework tag/path and cause, with zero install calls. |
| Wrong name | Docs manifest name differs. | Mismatch reported and zero install calls. |
| Wrong component | Docs component differs from `framework`. | Mismatch reported and zero install calls. |
| Wrong version | Docs marker differs from `X`. | Expected and observed versions reported and zero install calls. |
| Unresolved | Missing/chained property, absent or duplicate direct dependency. | POM source and unsupported resolution reason reported, with zero install calls and no guessed Framework version. |
| Snapshot | Product or resolved starter version ends in `-SNAPSHOT`. | Release-only limitation reported, with zero install calls and no branch fallback. |

Automated fixture tests can cover all unresolved variants. The actual fresh replay must include at least one unresolved variant in each product, both successful version forms, missing docs, and all three marker mismatches. One owning replay also injects an installation failure after a successful first host operation and verifies actual partial state and reporting.

For Sidecar, include a source fixture captured from published `v1.0.0-beta.4` and Framework `v1.0.0-beta.9` with provenance. For Cloud use an explicitly synthetic release source because origin has no release tags, and include real Framework beta.10 docs in at least one integration fixture where feasible. Existing historical release files remain unchanged. Source fixture capture must preserve complete docs or deliberately identify reduced synthetic resources and avoid claiming full released bundle proof for a reduced fixture.

### Product metadata and validation integration

Cloud's new installer receives separate validation and official schema checks. Console's existing exact six-file bundle remains covered by its existing tests. Sidecar's installer joins product version round trips and marker checks, with existing authoring Framework marker coverage preserved. Current snapshot development metadata can pass consistency checks even though installers refuse snapshots as installation targets.

## Safe Verification Commands

Run from Framework.

```text
python scripts/loomspan_version.py check
python -m unittest discover scripts/tests -v
uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-docs
```

Run from Cloud `platform`.

```text
go test ./internal/agentskills ./internal/buildtool
uv run --frozen --project skills-ref-validation skills-ref validate ./agent-skills/loomspan-console
uv run --frozen --project skills-ref-validation skills-ref validate ./agent-skills/loomspan-cloud-install
```

The implementation must document the exact command for its new test-only host tests and actual replay. Run additional Cloud tests only if changed code reaches additional packages. A full Cloud build is not required for Markdown and scoped validation changes unless implementation evidence expands the affected path.

Run from Sidecar.

```text
python scripts/sidecar_version.py check
python -m unittest discover -s scripts -p 'test_sidecar_version.py' -v
python -m unittest discover -s scripts -p 'test_agent_skills.py' -v
python -m unittest discover -s agent-skills/loomspan-sidecar-authoring/client -p 'test_*.py' -v
```

Run its new fixture-host test command and actual replay as documented by implementation. If production Java types change in Framework, run `LoomspanPublicSurfaceArchitectureTest` and any affected runtime tests. Java builds, browser tests, Docker, and native release packaging add no installation proof for the planned skill-only change.

## Acceptance-Criteria Traceability

| Acceptance criterion | Required evidence |
| --- | --- |
| Standalone release installation using Framework alone | Docs-only version/distribution checks, usable Framework instructions, complete resources, and standalone actual host replay with Framework-only reads. |
| Cloud selects starter from its execution-engine POM | Literal and property actual replay at a distinct synthetic Cloud product version, installed bytes and transcript, and owning validation integration. |
| Sidecar selects starter from its root POM | Literal and property actual replay, published beta.4/beta.9 evidence, installed bytes and transcript, and owning version/validation integration. |
| Missing or mismatched docs fail without substitution | Both installers replay missing/name/component/version cases, report exact source/reason, and show zero install calls or substituted source reads. |

## Exit Criteria

- [ ] Red tests fail for the intended missing distribution/installer behavior before implementation.
- [x] Required focused automated suites pass and actual commands/results are recorded.
- [x] Actual host replays establish every acceptance criterion with inspected source files and filesystem evidence.
- [x] The final fresh Step 5 independently replays the final candidate and finds no actionable issues.
- [x] Source mismatches stop before host writes, product versions remain independent, and no newer/branch/user-guessed docs appear in transcripts.
- [x] Owning docs, release checks, and fixtures reflect the shipped inventory.
- [x] The final report distinguishes actual released-source evidence, synthetic Cloud evidence, and any unavailable check.

## Optional Developer Checks

Observe a successful workflow in the developer's preferred real host after release. This is nonblocking because the required fixture host exercises supported installation operations and validates the exact installed files. Cloud's first real published tag can subsequently be exercised with the same workflow. Synthetic release evidence is the current Cloud verification limit and must be disclosed.

## Implementation verification notes

The Framework distribution red test ran before implementation. Downstream
baseline absence was verified afterward against preserved baseline Git sources,
including the new Sidecar manifest test against a temporary baseline archive.
The implementation receipts record actual commands, outcomes and final-candidate
replay evidence. Fresh independent review remains required.
