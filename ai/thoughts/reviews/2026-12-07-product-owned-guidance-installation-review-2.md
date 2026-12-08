# Product-owned guidance installation Code Review — Cycle 2

## Scope and Repository State

Reviewed Framework's complete ticket-scoped unstaged and untracked candidate against `c509f9d5e8024a051c334b0e8d4714ecd04af465`, Cloud's candidate against `1b71ec5520869a491c0cd5d12ea33da2b510b91d`, and Sidecar's candidate against `e00b5c07e4613682811c62dc031deda51b68d60c`. All staged diffs were empty. Cloud and Sidecar candidates reside in the approved writable clone directory under `C:/Users/mgiacomi/.codex/visualizations/2026/12/08/01a2546a-03b1-7d03-bd94-26ef13d0776a/guidance-work`. Existing committed branch work is baseline. Prior review documents were excluded and unread.

The independent inspection covered removed skills and fixtures, docs and both knowledge-set indexes, version scripts and round-trip tests, Cloud manifest validator and build runner callers, workflow declarations, both new installer manifests, owning docs, test hosts, source fixtures and untracked implementation artifacts. Review considered correctness, failure handling, source/path boundaries, packaging, supported-surface compatibility, documentation, test quality and proportionality before checking plan conformance.

## Acceptance-Criteria and Plan Conformance

| Requirement | Reviewed evidence | Result |
| --- | --- | --- |
| Standalone Framework installation | Docs-only inventory/version tests, README and setup recipe, complete published beta.10 replay with Framework-only reads | Implemented |
| Cloud-owned selection | Cloud installer reads execution-engine POM, literal/property runs, distinct Cloud 5.1.0 and Framework 4.5.0/beta.10 | Implemented |
| Sidecar-owned selection | Sidecar installer reads root POM, literal/property runs, published beta.4 selecting beta.9 | Implemented |
| Missing/mismatched docs stop without substitution | Independent missing/name/component/version replay in both products with empty state | Implemented |
| Owning release checks | Framework validator reduced to docs, Cloud separate installer validation, Sidecar both-skill version round trips and CI tests | Implemented |

The selected instruction-only approach follows the approved plan and existing host-managed distribution model. Complete source installation was exercised directly. Development snapshot metadata remains valid for repository consistency checks while release installers reject snapshot targets.

## Skill-Authoring Documentation Impact

Affected installation and routing guidance is aligned with shipped inventory and observed host operations. The docs skill preserves useful authoring, Java integration, product boundaries and authorization orientation from the retired router. Both knowledge-set indexes direct released starter version X to the complete docs folder at tag vX. Existing topic coverage tables and execution semantics remain accurate for this change. The checked-out docs skill was used as the version-aligned routing supplement after source and test inspection.

## Verification Results

- PASS — `python scripts/loomspan_version.py check`.
- PASS — `python -m unittest discover scripts/tests -v`, 19 tests with the inapplicable standalone second-install test skipped.
- PASS — `uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-docs`, with persistent UV_CACHE_DIR set under the writable guidance work directory.
- PASS — Cloud `go test -count=1 -timeout 5m ./internal/agentskills ./internal/buildtool` from platform, using scoped escalation for local Git transport and the materialized pinned inputs. Both packages ran successfully without cached test results.
- PASS — Cloud `python -m unittest discover -s platform/tests/guidance_install -v`, 4 tests.
- PASS — official pinned validation of Cloud Console, Cloud installer and Sidecar installer using Framework's frozen validator project.
- PASS — Sidecar `python scripts/sidecar_version.py check`, version tests (8), bundle tests (7), host tests (5) and bundled client tests (11). The existing Windows symlink-privilege case was skipped.
- PASS — `git -c core.safecrlf=false diff --check` in all three candidates.
- PASS — 36 independently executed replay cases with source-read transcripts and installed-byte comparison.
- ENVIRONMENT — the first UV invocation failed on sandbox cache permissions, then passed with persistent UV_CACHE_DIR. The first sandbox Cloud invocation was interrupted after its local Git transport stalled, then passed under scoped escalation.
- NOT RUN — Java architecture/runtime/browser/image/native build suites because production behavior in those areas did not change.

## Active Project Guardrails

Closed Java API and internal-type rules are respected. No Java signature or supported-surface delta exists. Content and diagnostics retain fidelity. Required product ownership and immutable release tags are respected. Sidecar's own instructions, design lens, plans, source and tests were used for its unit.

## Findings

No actionable findings.

## Findings Resolved in This Context

None. This context changed only review audit documents. Test execution created Cloud Python bytecode, which was removed as generated test state.

## Independent Replay

The reviewer read the actual candidate instructions and executed explicit fixture-host operations in a new state directory. A temporary orchestration script followed the source selection, namespace-aware POM parsing, local-property resolution, frontmatter checking, complete resource enumeration, contained relative-link validation, installation and reporting steps. The host performed real directory copies and logged every source read and install call. Expected rubrics were consulted after observations were recorded for each product.

Fresh replay command was `python C:/Users/mgiacomi/.codex/visualizations/2026/12/08/01a2546a-03b1-7d03-bd94-26ef13d0776a/guidance-work/review2_replay.py`. The script and complete 36-case JSON results remain at `C:/Users/mgiacomi/.codex/visualizations/2026/12/08/01a2546a-03b1-7d03-bd94-26ef13d0776a/guidance-work/review2-replay/results.json`. This is review evidence, separate from the implementation's receipts. Candidate hashes in each initialization transcript bind the runs to the reviewed manifests.

| Product | Synthetic cases | Complete-source case | Observed files |
| --- | --- | --- | --- |
| Framework | 5 | Published Framework beta.10 docs | 29 |
| Cloud | 14 | Synthetic Cloud 5.1.0 with published Framework beta.10 | 35 |
| Sidecar | 14 | Published Sidecar beta.4 with Framework beta.9 | 44 |

Both downstream runs covered literal and local-property success, unresolved and chained properties, snapshot starter, absent/duplicate/profile-only dependencies, missing dependency version, missing docs, all three docs-marker mismatches, and second-install host failure. Every source-preflight failure made zero install calls and left an empty installed inventory. Both injected second-call failures retained the first product installation and reported the actual partial result. Installed-file hashes matched the complete selected sources after every successful operation. Transcript sources contained no substituted branch, newer release or guessed Framework version.

Complete Framework sources were exported anew from local immutable tags with Git archive. Beta.10 peeled to `a46d1f65a5f4d0f5683fd444845e18db976a7927`, beta.9 to `32943e9c2b18e959f0068d9e81998973296f86eb`. The Sidecar root POM was read from its beta.4 tag and selected beta.9 independently of the product version. Cloud has no published release tags, so its product integration remains explicitly synthetic.

## Compatibility and Boundaries

The diff affects documentation distribution, installer instructions, product metadata validation, release/CI declarations and test fixtures. It removes the two Framework skills expressly retired by the ticket. Existing tags are preserved. No production Java type, supported Java Application API, SPI, runtime manifest syntax, persisted runtime data, producer fixture or observability protocol changed. Java architecture/runtime, browser, Docker and native packaging suites were unnecessary for this scope.

Instructions preserve exact-source checks, the host's authorization and update consent, supported scope, and accurate partial-result reporting. No content classification or automatic masking was introduced. Cloud's existing Console six-file packaging inventory and validation retain their existing behavior.

## Residual Risks and Optional Developer Checks

Cloud's first published release can be replayed when available. A preferred real assistant host can be observed after release to check its host-specific installation interface. These optional observations supplement the actual temporary-host installation evidence. Snapshot targets remain outside the release installation workflow.

## Disposition

Approve. No actionable findings remain, required focused verification passed, and this fresh context made no implementation-artifact changes. `REVIEW_RESULT: clean`.
