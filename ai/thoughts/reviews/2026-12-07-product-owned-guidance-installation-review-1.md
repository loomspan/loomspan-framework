# Product-owned guidance installation review, cycle 1

## Findings

No actionable findings remain after the correction below. This context changed
implementation documentation, so a fresh review is required.

## Findings resolved in this context

### [P3] Make the bundled installation advice describe published tags

- Location `agent-skills/loomspan-docs/references/skill-authoring/README.md:14`
  and `agent-skills/loomspan-docs/references/java-api/README.md:17`.
- The new release installation flow directs consumers into these knowledge sets,
  whose entry text still deferred matching-tag installation until releases exist.
  Framework tags beta.9 and beta.10 already supply the exact docs used in the
  installer replay. This advice conflicted with the release installation recipe.
- Replaced the conditional advice with installing the complete docs directory at
  Framework tag `vX` for released starter dependency `X`. The source-checkout
  instruction remains available for development work.
- Re-ran all Framework Python contracts and the pinned official skill validator.
  Both passed after the change. The complete diff was reviewed again.

## Scope and repository state

Reviewed the unstaged and untracked ticket changes against Framework `c509f9d`,
Cloud `1b71ec5`, and Sidecar `e00b5c0`. There were no staged changes. Pre-existing
local commits are outside this ticket's diff. Framework is the actual checkout.
Cloud and Sidecar candidates are the writable clones under
`C:/Users/mgiacomi/.codex/visualizations/2026/12/08/01a2546a-03b1-7d03-bd94-26ef13d0776a/guidance-work`.
The downstream original checkouts were outside the edit scope.

The review covered owning installer manifests, Framework docs distribution and
all changed consumer recipes, metadata/version coordination, Cloud build preflight
validation and workflow declarations, Sidecar version/release checks, fixture
inputs and expected rubrics, and test-host source/read/install operations.
Untracked test and implementation artifacts were included. Prior reviews were
absent and were not consulted. Initial defect inspection and verification preceded
the documentation correction and final conformance review.

## Independent installer replay

The reviewer read the actual candidate instructions and used each repository's
test host through explicit resolve/read/list/install/report calls. Independent
scratch orchestration parsed only direct POM dependencies, read manifests, checked
complete resource inventories and relative links, and performed real temporary
directory installation. Expected rubrics were read after observations were saved.
No selection logic was added to production or the fixture hosts.

Commands executed from Framework were

```text
python C:/Users/mgiacomi/.codex/visualizations/2026/12/08/01a2546a-03b1-7d03-bd94-26ef13d0776a/guidance-work/review1-replay.py
python C:/Users/mgiacomi/.codex/visualizations/2026/12/08/01a2546a-03b1-7d03-bd94-26ef13d0776a/guidance-work/review1-published.py
```

Ordered source operations, candidate manifest hashes, observations, and installed
SHA-256 inventories are saved under the same parent directory in `review1-replay`.
Captured immutable sources and peeled commit provenance are in
`review1-captured-sources`. Every installed file was compared with its selected
source bytes. The fixture-host commands used by the scratch orchestration are
also documented in each owning fixture README.

| Replay | Observed result |
| --- | --- |
| Framework five synthetic cases | One docs-only success, and zero install calls for missing docs or wrong name, component or version. Source operations accessed Framework alone. |
| Cloud fourteen synthetic cases | Product 5.1.0 selected Framework 4.5.0 for literal and local-property versions. Missing/mismatched docs and unresolved, chained, snapshot, absent, duplicate, missing-version and profile-only dependency cases made zero install calls. |
| Sidecar fourteen synthetic cases | Product 2.3.0 selected Framework 4.5.0 for literal and local-property versions, with the same failure matrix and zero writes. |
| Injected host failures | Both downstream replays retained the successful product installation when the second host operation failed. Installed state and failure were reported accurately. |
| Complete standalone release | Framework beta.10 installed 29 byte-matching files using Framework alone. |
| Complete Cloud integration | Synthetic Cloud 5.1.0 installed its complete six-file Console guidance plus the 29 files from published Framework beta.10. |
| Complete published Sidecar integration | Sidecar beta.4's actual root POM selected Framework beta.9. Complete authoring and docs folders installed 44 byte-matching files. |

The complete-source captures peeled Framework beta.10 to
`a46d1f65a5f4d0f5683fd444845e18db976a7927`, Framework beta.9 to
`32943e9c2b18e959f0068d9e81998973296f86eb`, and Sidecar beta.4 to
`49b290c69371a34e215977e71a1d1e99dfdddfa0`. Cloud product evidence is explicitly
synthetic, as its release publication is unavailable for this test.

## Verification results

- PASS `python scripts/loomspan_version.py check` from Framework.
- PASS `python -m unittest discover scripts/tests -v` from Framework, 19 tests
  with one standalone partial-install case inapplicable and skipped. Repeated
  successfully after the two documentation edits.
- PASS `uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-docs`
  from Framework, including after the correction.
- PASS `go test -timeout 5m ./internal/agentskills ./internal/buildtool` from
  Cloud `platform`, using the already materialized exact pinned inputs.
- PASS `python -m unittest discover -s tests/guidance_install -v` from Cloud
  `platform`, four tests.
- PASS `uv run --frozen --project skills-ref-validation skills-ref validate ./agent-skills/loomspan-console`
  and the same command for `./agent-skills/loomspan-cloud-install` from Cloud `platform`.
- PASS `python scripts/sidecar_version.py check` from Sidecar.
- PASS `python -m unittest discover -s scripts -p 'test_sidecar_version.py' -v`,
  eight Sidecar tests.
- PASS `python -m unittest discover -s scripts -p 'test_agent_skills.py' -v`,
  seven Sidecar tests, with the existing Windows symlink-privilege case skipped.
- PASS `python -m unittest discover -s scripts/guidance_install -v`, five Sidecar tests.
- PASS `python -m unittest discover -s agent-skills/loomspan-sidecar-authoring/client -p 'test_*.py' -v`,
  eleven Sidecar tests.
- PASS Sidecar installer schema validation through Framework's pinned environment,
  using `uv run --frozen --project skills-ref-validation skills-ref validate`
  followed by the absolute Sidecar candidate installer path.
- PASS both independent replay commands above, 33 synthetic cases and three
  complete-source integrations, with installed byte/inventory and rubric assertions.
- PASS `git -c core.safecrlf=false diff --check` in each candidate repository.
- NOT RUN Java architecture/runtime, browser, image and native release build
  suites. No Java production type, runtime path or native archive content changed.

The first default-sandbox Cloud Go invocation was interrupted because its local
Git transport fixture required the scoped execution escalation also identified
by implementation. The escalated focused command passed, including the package
tests that preserve the existing Console archive inventory. Initial `uv` commands
could not persist interpreter data in the per-command sandbox cache. The repeated
commands passed with `UV_CACHE_DIR` set to the writable `guidance-work/uv-cache`.
The Go invocations used `GOCACHE` at `guidance-work/go-cache`.

## Requirements and plan conformance

All four acceptance criteria have implementation and observed behavior evidence.
Framework ships only the docs skill and preserves useful authoring/Java routing.
Cloud reads the execution-engine POM and Sidecar reads its root POM. Both require
one direct starter dependency, accept literal/local-property release versions,
fetch exact Framework tag docs during installation, validate all three markers,
and preflight both complete source folders before host installation. Missing or
mismatched docs cannot cause fallback selection under the instructions and did
not cause writes in replay. Product versions differ from Framework in both
downstream success cases. Snapshot development markers remain consistent while
installation targets are released versions.

The instruction-only ownership choice is deliberate in the plans and matches
the existing host-managed model. Installation requires host exact-source reading
and supported skill management. The replay hosts establish actual filesystem
outcomes and source-selection decisions. Static fixture tests alone were not
used to claim installation correctness.

The ticket explicitly authorizes retirement of the Framework router and universal
installer. Owning recipes, validators, workflows and fixtures were updated
atomically. Historical tags and captured historical source fixtures retain their
original bytes. Java Application API, SPI, runtime configuration, persistence,
diagnostic formats and the Console cross-component protocol have no delta.
There are no compatibility shims or new application-facing types.

## Skill-authoring documentation impact

Affected through installation and product routing. Reviewed the docs skill,
both knowledge-set entry points, setup/adoption/Console/release recipes, and
downstream installer and authoring guidance. Installation wording is aligned
after the correction. Progressive topic routing and complete bundle resource
links pass their existing source contracts. Runtime authoring/API semantics and
their coverage tables retain their existing evidence. No runtime claim was
inferred from differing installed documentation. The LLM-facing instructions are
usable with one selected product version and preserve source-specific diagnostics.

## Open questions and residual risks

No unresolved product decision remains. Cloud has synthetic product-release
evidence until a published tag is available. Installation in the user's preferred
real host can be observed after release. That optional observation does not
replace the required temporary-host replay performed here.

The original downstream checkouts still require transfer of the verified
candidate and byte/diff equivalence checks before local commits. Those operations
belong to the orchestrator after a fresh clean review.

## Disposition

Candidate clean after one resolved P3 documentation finding. Fresh review is
required because this context changed two implementation documentation files.
`REVIEW_RESULT: fixes-applied`.
