# Product-owned guidance installation implementation

Implemented the approved Full 5-Step Pipeline plan. Guidance installation stays
host-managed and instruction-driven. Test-only hosts expose explicit immutable
source reads, enumeration, and temporary complete directory installation. The
executing assistant selected sources after reading the candidate instructions and
actual POM/manifests, then compared observations to expected rubrics afterward.

## Replay evidence

The adjacent `2026-12-07-product-owned-guidance-installation-replay.json` records
candidate manifest SHA-256, source reads and file hashes, ordered host calls,
installed file inventories and actual reported outcomes. Installation state and
complete captured sources remain under
`C:/Users/mgiacomi/.codex/visualizations/2026/12/08/01a2546a-03b1-7d03-bd94-26ef13d0776a/guidance-work/implementation-replay-final`.
Expected rubrics were read after reports were written. Every source failure had
zero install calls. No branch, newer release, or guessed Framework docs were read.

Temporary Python orchestration scripts invoked the fixture host API and were
removed after recording evidence. The owning fixture README documents CLI operation
forms for fresh independent replay. The host itself has no version resolver or
expected-answer input.

The standalone fixture replay covered literal release success, missing docs,
and wrong name, component and version. Its source read transcript contains
Framework alone. Complete published Framework beta.10 docs were also installed
from Git tag `v1.0.0-beta.10`, peeled commit
`a46d1f65a5f4d0f5683fd444845e18db976a7927`. All 29 files and their bytes matched.

## Verification

- PASS `python scripts/loomspan_version.py check`.
- PASS `python -m unittest discover scripts/tests -v`, 19 tests, with the one
  standalone partial-host test skipped because standalone has one install operation.
- PASS `uv run --frozen --project skills-ref-validation skills-ref validate agent-skills/loomspan-docs`.
- The new distribution test failed before implementation on the retired skills.
- Java architecture/runtime tests were unnecessary because no production Java
  type or runtime behavior changed. The public-surface delta is empty.

## Documentation assessment

Installation and routing changes are aligned with the shipped inventory and
source-selection instructions. Both existing knowledge sets remain self-contained.
Application authoring and execution semantics did not change.

## Remaining pipeline work

Fresh independent Step 5 must replay the final candidate and establish completion.
The orchestrator will transfer verified downstream changes to the original checkouts,
verify equivalence and create the requested local commits after a clean review.
An optional real-host observation after release can confirm host-specific integration.
Cloud's first published release can be replayed when it exists.
